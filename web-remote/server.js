#!/usr/bin/env node
'use strict';

const http = require('node:http');
const https = require('node:https');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const crypto = require('node:crypto');

const PORT = process.env.PORT === undefined ? 8080 : Number(process.env.PORT);
const BIND = process.env.HOST || '0.0.0.0';
const CODE_TTL_MS = Number(process.env.CODE_TTL_MS) || 5 * 60_000;
const LOCKOUT_MS = Number(process.env.LOCKOUT_MS) || 15 * 60_000;
const BACKOFF_BASE_MS = Number(process.env.BACKOFF_BASE_MS ?? 500);
const MAX_FAILURES = 5;
const APPROVAL_TIMEOUT_MS = 60_000;
const HOST_GRACE_MS = 20_000;
const VIEWER_GRACE_MS = 15_000;
const HEARTBEAT_MS = 15_000;
const MAX_BODY_BYTES = 64 * 1024;
const PUBLIC_DIR = path.join(__dirname, 'public');
const SECRET = crypto.randomBytes(32);

const AUTH_ERROR = 'That code or PIN is not valid, or it has expired.';
const LOCKED_ERROR = 'Too many attempts. Please wait a while and try again.';

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.ico': 'image/x-icon',
  '.json': 'application/json',
  '.webmanifest': 'application/manifest+json',
};

const SECURITY_HEADERS = {
  'Content-Security-Policy': [
    "default-src 'self'",
    "script-src 'self'",
    "style-src 'self'",
    "img-src 'self' data:",
    "media-src 'self' blob:",
    "connect-src 'self' ws://127.0.0.1:52845",
    "frame-ancestors 'none'",
    "base-uri 'none'",
    "form-action 'none'",
  ].join('; '),
  'X-Content-Type-Options': 'nosniff',
  'Referrer-Policy': 'no-referrer',
  'Cross-Origin-Opener-Policy': 'same-origin',
};

// sessionId -> host record; token -> connected client (host or viewer)
const hosts = new Map();
const clients = new Map();

const randomToken = () => crypto.randomBytes(32).toString('base64url');
const mac = (value) => crypto.createHmac('sha256', SECRET).update(value).digest();

function scrypt(pin, salt) {
  return new Promise((resolve, reject) =>
    crypto.scrypt(pin, salt, 32, { N: 16384, r: 8, p: 1 }, (err, key) => (err ? reject(err) : resolve(key))));
}

// ---------- brute-force protection ----------

const failures = new Map();
const attempts = new Map();

function blockedFor(key) {
  const entry = failures.get(key);
  return entry ? Math.max(0, entry.until - Date.now()) : 0;
}

function recordFailure(key) {
  const now = Date.now();
  const entry = failures.get(key) || { count: 0, lockouts: 0, until: 0, last: 0 };
  entry.count += 1;
  entry.last = now;
  if (entry.count >= MAX_FAILURES) {
    entry.lockouts += 1;
    entry.count = 0;
    entry.until = now + LOCKOUT_MS * 2 ** Math.min(entry.lockouts - 1, 6);
  } else {
    entry.until = now + BACKOFF_BASE_MS * 2 ** (entry.count - 1);
  }
  failures.set(key, entry);
}

function withinRate(key, limit, windowMs = 60_000) {
  const now = Date.now();
  const recent = (attempts.get(key) || []).filter((t) => now - t < windowMs);
  recent.push(now);
  attempts.set(key, recent);
  return recent.length <= limit;
}

// ---------- sessions ----------

function createClient(role, host) {
  const client = { token: randomToken(), role, host, stream: null, queue: [], lastSeen: Date.now() };
  clients.set(client.token, client);
  return client;
}

function writeEvent(res, message) {
  res.write(`data: ${JSON.stringify(message)}\n\n`);
}

function send(client, message) {
  if (!client) return;
  if (client.stream) writeEvent(client.stream, message);
  else if (client.queue.length < 500) client.queue.push(message);
}

function issueCode(host) {
  const code = String(crypto.randomInt(0, 1e12)).padStart(12, '0');
  host.codeMac = mac(code);
  host.codeExpiresAt = Date.now() + CODE_TTL_MS;
  return { code, ttlMs: CODE_TTL_MS, expiresAt: host.codeExpiresAt };
}

function findHostByCode(code) {
  const candidate = mac(code);
  const now = Date.now();
  let match = null;
  for (const host of hosts.values()) {
    if (host.mode !== 'code' || !host.codeMac || host.codeExpiresAt < now) continue;
    if (crypto.timingSafeEqual(candidate, host.codeMac)) match = host;
  }
  return match;
}

const DUMMY_SALT = crypto.randomBytes(16);
let dummyHash = null;

async function pinMatches(host, pin) {
  const usable = host && host.mode === 'device';
  const salt = usable ? host.pinSalt : DUMMY_SALT;
  const key = await scrypt(String(pin), salt);
  if (!usable) {
    dummyHash ||= await scrypt('000000', DUMMY_SALT);
    crypto.timingSafeEqual(key, dummyHash);
    return false;
  }
  return crypto.timingSafeEqual(key, host.pinHash);
}

function drop(client, reason, { notifyPeer = true } = {}) {
  if (!clients.delete(client.token)) return;
  clearTimeout(client.approvalTimer);
  client.stream?.end();
  client.stream = null;
  const host = client.host;
  if (client.role === 'host') {
    hosts.delete(host.id);
    if (host.viewer) {
      send(host.viewer, { type: 'peer-left', reason: 'host-left' });
      drop(host.viewer, reason, { notifyPeer: false });
    }
  } else if (host.viewer === client) {
    host.viewer = null;
    if (notifyPeer) send(host.client, { type: 'peer-left', reason });
  }
}

const cleanName = (value, fallback) =>
  (typeof value === 'string' ? value.replace(/[\u0000-\u001f\u007f]/g, '').trim().slice(0, 40) : '') || fallback;

// ---------- HTTP helpers ----------

function json(res, status, body, headers = {}) {
  res.writeHead(status, { ...SECURITY_HEADERS, 'Content-Type': 'application/json', 'Cache-Control': 'no-store', ...headers });
  res.end(JSON.stringify(body));
}

function tooMany(res, ms) {
  const seconds = Math.max(1, Math.ceil(ms / 1000));
  json(res, 429, { error: LOCKED_ERROR, retryAfter: seconds }, { 'Retry-After': String(seconds) });
}

function readJson(req) {
  return new Promise((resolve, reject) => {
    let size = 0;
    const chunks = [];
    req.on('data', (chunk) => {
      size += chunk.length;
      if (size > MAX_BODY_BYTES) {
        reject(Object.assign(new Error('Request too large.'), { status: 413 }));
        req.destroy();
      } else chunks.push(chunk);
    });
    req.on('end', () => {
      try {
        const parsed = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}');
        resolve(parsed && typeof parsed === 'object' ? parsed : {});
      } catch {
        reject(Object.assign(new Error('Invalid JSON.'), { status: 400 }));
      }
    });
    req.on('error', reject);
  });
}

const clientIp = (req) => (req.socket.remoteAddress || 'unknown').replace(/^::ffff:/, '');

function authed(body, role) {
  const client = typeof body.token === 'string' ? clients.get(body.token) : null;
  if (!client || (role && client.role !== role)) return null;
  client.lastSeen = Date.now();
  return client;
}

// ---------- API ----------

const routes = {
  async 'POST /api/host'(req, res, body) {
    if (!withinRate(`host:${clientIp(req)}`, 10)) return tooMany(res, 60_000);
    const mode = body.mode === 'device' ? 'device' : 'code';
    const host = { id: crypto.randomBytes(16).toString('hex'), mode, askFirst: Boolean(body.askFirst), viewer: null };

    if (mode === 'device') {
      if (typeof body.pin !== 'string' || !/^\d{6}$/.test(body.pin)) return json(res, 400, { error: 'PIN must be exactly 6 digits.' });
      host.name = cleanName(body.name, '');
      if (!host.name) return json(res, 400, { error: 'Give this device a name.' });
      host.pinSalt = crypto.randomBytes(16);
      host.pinHash = await scrypt(body.pin, host.pinSalt);
    } else {
      host.name = cleanName(body.name, 'Support session');
    }

    host.client = createClient('host', host);
    hosts.set(host.id, host);
    const code = mode === 'code' ? issueCode(host) : {};
    json(res, 200, { token: host.client.token, id: host.id, mode, name: host.name, ...code });
  },

  'POST /api/host/code'(req, res, body) {
    const client = authed(body, 'host');
    if (!client) return json(res, 401, { error: 'Session not found.' });
    const host = client.host;
    if (host.mode !== 'code') return json(res, 400, { error: 'This session does not use support codes.' });
    if (host.viewer) return json(res, 409, { error: 'A viewer is already connected.' });
    json(res, 200, issueCode(host));
  },

  'POST /api/host/decide'(req, res, body) {
    const client = authed(body, 'host');
    if (!client) return json(res, 401, { error: 'Session not found.' });
    const viewer = client.host.viewer;
    if (!viewer || viewer.approved) return json(res, 409, { error: 'No pending request.' });
    clearTimeout(viewer.approvalTimer);
    if (body.allow === true) {
      viewer.approved = true;
      send(viewer, { type: 'approved' });
      send(client, { type: 'viewer-joined', name: viewer.name });
    } else {
      send(viewer, { type: 'denied' });
      drop(viewer, 'denied', { notifyPeer: false });
    }
    json(res, 200, { ok: true });
  },

  'POST /api/host/kick'(req, res, body) {
    const client = authed(body, 'host');
    if (!client) return json(res, 401, { error: 'Session not found.' });
    const viewer = client.host.viewer;
    if (viewer) {
      send(viewer, { type: 'peer-left', reason: 'kicked' });
      drop(viewer, 'kicked', { notifyPeer: false });
    }
    json(res, 200, { ok: true });
  },

  'GET /api/devices'(req, res) {
    const devices = [...hosts.values()]
      .filter((host) => host.mode === 'device')
      .map((host) => ({ id: host.id, name: host.name, online: Boolean(host.client.stream) }));
    json(res, 200, { devices });
  },

  async 'POST /api/join'(req, res, body) {
    const ip = clientIp(req);
    if (!withinRate(`join:${ip}`, 20)) return tooMany(res, 60_000);

    const ipKey = `ip:${ip}`;
    const deviceId = typeof body.deviceId === 'string' ? body.deviceId : null;
    const targetKey = deviceId ? `device:${deviceId}` : null;
    const wait = Math.max(blockedFor(ipKey), targetKey ? blockedFor(targetKey) : 0);
    if (wait > 0) return tooMany(res, wait);

    let host = null;
    if (deviceId) {
      const candidate = hosts.get(deviceId);
      const pin = typeof body.pin === 'string' && /^\d{6}$/.test(body.pin) ? body.pin : '';
      if (await pinMatches(candidate, pin) && pin) host = candidate;
    } else if (typeof body.code === 'string') {
      const code = body.code.replace(/[\s-]/g, '');
      if (/^\d{12}$/.test(code)) host = findHostByCode(code);
    }

    if (!host || !clients.has(host.client.token)) {
      recordFailure(ipKey);
      if (targetKey) recordFailure(targetKey);
      return json(res, 401, { error: AUTH_ERROR });
    }
    if (targetKey) failures.delete(targetKey);
    if (host.viewer) return json(res, 409, { error: 'Someone is already connected to this screen.' });
    if (host.mode === 'code') host.codeMac = null;

    const viewer = createClient('viewer', host);
    viewer.name = cleanName(body.name, 'Remote viewer');
    viewer.approved = !host.askFirst;
    host.viewer = viewer;

    if (viewer.approved) {
      send(host.client, { type: 'viewer-joined', name: viewer.name });
    } else {
      send(host.client, { type: 'join-request', name: viewer.name, timeoutMs: APPROVAL_TIMEOUT_MS });
      viewer.approvalTimer = setTimeout(() => {
        send(viewer, { type: 'denied', reason: 'timeout' });
        send(host.client, { type: 'join-cancelled' });
        drop(viewer, 'timeout', { notifyPeer: false });
      }, APPROVAL_TIMEOUT_MS);
    }
    json(res, 200, { token: viewer.token, hostName: host.name, pending: !viewer.approved });
  },

  'POST /api/session'(req, res, body) {
    const client = authed(body);
    if (!client) return json(res, 401, { error: 'Session not found.' });
    json(res, 200, { ok: true, role: client.role });
  },

  'POST /api/signal'(req, res, body) {
    const client = authed(body);
    if (!client) return json(res, 401, { error: 'Session not found.' });
    const host = client.host;
    const viewer = host.viewer;
    const isPeer = client.role === 'host' ? viewer?.approved : client === viewer && client.approved;
    if (!isPeer) return json(res, 409, { error: 'Not connected to a peer.' });
    if (!body.data || typeof body.data !== 'object') return json(res, 400, { error: 'Missing data.' });
    send(client.role === 'host' ? viewer : host.client, { type: 'signal', data: body.data });
    json(res, 200, { ok: true });
  },

  'POST /api/leave'(req, res, body) {
    const client = authed(body);
    if (client) drop(client, 'left');
    json(res, 200, { ok: true });
  },
};

function openEvents(req, res, url) {
  const client = clients.get(url.searchParams.get('token') || '');
  if (!client) return json(res, 401, { error: 'Session not found.' });

  res.writeHead(200, {
    ...SECURITY_HEADERS,
    'Content-Type': 'text/event-stream',
    'Cache-Control': 'no-store',
    Connection: 'keep-alive',
    'X-Accel-Buffering': 'no',
  });
  res.write('retry: 2000\n\n');
  client.stream?.end();
  client.stream = res;
  client.lastSeen = Date.now();
  writeEvent(res, { type: 'ready' });
  for (const message of client.queue.splice(0)) writeEvent(res, message);

  req.on('close', () => {
    if (client.stream !== res) return;
    client.stream = null;
    client.lastSeen = Date.now();
  });
}

function serveStatic(req, res, url) {
  let pathname;
  try {
    pathname = decodeURIComponent(url.pathname);
  } catch {
    return json(res, 400, { error: 'Bad path.' });
  }
  if (pathname.endsWith('/')) pathname += 'index.html';
  const file = path.normalize(path.join(PUBLIC_DIR, pathname));
  if (!file.startsWith(PUBLIC_DIR + path.sep)) return json(res, 404, { error: 'Not found.' });

  fs.stat(file, (err, stat) => {
    if (err || !stat.isFile()) return json(res, 404, { error: 'Not found.' });
    res.writeHead(200, {
      ...SECURITY_HEADERS,
      'Content-Type': MIME[path.extname(file)] || 'application/octet-stream',
      'Content-Length': stat.size,
      'Cache-Control': 'no-cache',
    });
    if (req.method === 'HEAD') return res.end();
    fs.createReadStream(file).pipe(res);
  });
}

async function handle(req, res) {
  const url = new URL(req.url, 'http://localhost');
  try {
    if (req.method === 'GET' && url.pathname === '/api/events') return openEvents(req, res, url);
    const route = routes[`${req.method} ${url.pathname}`];
    if (route) {
      const body = req.method === 'POST' ? await readJson(req) : {};
      return await route(req, res, body);
    }
    if (url.pathname.startsWith('/api/')) return json(res, 404, { error: 'Not found.' });
    if (req.method !== 'GET' && req.method !== 'HEAD') return json(res, 405, { error: 'Method not allowed.' });
    serveStatic(req, res, url);
  } catch (err) {
    if (!res.headersSent) json(res, err.status || 500, { error: err.status ? err.message : 'Server error.' });
    if (!err.status) console.error(err);
  }
}

// ---------- housekeeping ----------

setInterval(() => {
  for (const client of clients.values()) if (client.stream) writeEvent(client.stream, { type: 'ping' });
}, HEARTBEAT_MS).unref();

setInterval(() => {
  const now = Date.now();
  for (const client of clients.values()) {
    if (client.stream) {
      client.lastSeen = now;
      continue;
    }
    const grace = client.role === 'host' ? HOST_GRACE_MS : VIEWER_GRACE_MS;
    if (now - client.lastSeen > grace) drop(client, 'timeout');
  }
  for (const host of hosts.values()) {
    if (host.codeMac && host.codeExpiresAt < now) {
      host.codeMac = null;
      send(host.client, { type: 'code-expired' });
    }
  }
  for (const [key, entry] of failures) if (entry.until < now && now - entry.last > 24 * 3600_000) failures.delete(key);
  for (const [key, stamps] of attempts) if (now - stamps[stamps.length - 1] > 60_000) attempts.delete(key);
}, 2000).unref();

// ---------- startup ----------

function loadTls() {
  const certPath = process.env.HTTPS_CERT || path.join(__dirname, 'cert.pem');
  const keyPath = process.env.HTTPS_KEY || path.join(__dirname, 'key.pem');
  if (!fs.existsSync(certPath) || !fs.existsSync(keyPath)) return null;
  return { cert: fs.readFileSync(certPath), key: fs.readFileSync(keyPath) };
}

const tls = loadTls();
const server = tls ? https.createServer(tls, handle) : http.createServer(handle);
server.requestTimeout = 0;
server.headersTimeout = 30_000;

server.listen(PORT, BIND, () => {
  const scheme = tls ? 'https' : 'http';
  const port = server.address().port;
  console.log(`DexoLink Remote is running (${tls ? 'HTTPS' : 'HTTP'})`);
  console.log(`  Local:   ${scheme}://localhost:${port}`);
  for (const nets of Object.values(os.networkInterfaces())) {
    for (const net of nets || []) {
      if (net.family === 'IPv4' && !net.internal) console.log(`  Network: ${scheme}://${net.address}:${port}`);
    }
  }
  if (!tls) console.log('  Note: other devices need HTTPS to share or use the clipboard. Run scripts/make-cert.sh.');
});

for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, () => {
    for (const client of clients.values()) client.stream?.end();
    server.close();
    process.exit(0);
  });
}
