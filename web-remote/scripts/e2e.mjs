#!/usr/bin/env node
// End-to-end check: starts the server and headless Chrome, runs the support-code
// flow between a host page and a viewer page, and verifies video frames arrive
// and that viewer input reaches the host over the data channel.
//
//   node scripts/e2e.mjs            try real getDisplayMedia, fall back to ?testSource=canvas
//   node scripts/e2e.mjs --canvas   use the canvas test source directly
//   CHROME=/path/to/chrome node scripts/e2e.mjs

import { spawn } from 'node:child_process';
import { mkdtemp, rm } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.join(path.dirname(fileURLToPath(import.meta.url)), '..');
const BROWSERS = [
  process.env.CHROME,
  '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
  '/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge',
  '/usr/bin/google-chrome',
  '/usr/bin/chromium',
].filter(Boolean);

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const children = [];
let profileDir;
let failures = 0;

function check(ok, label, detail = '') {
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${label}${detail ? `  (${detail})` : ''}`);
  if (!ok) failures += 1;
  return ok;
}

function freePort() {
  return new Promise((resolve, reject) => {
    const probe = createServer();
    probe.once('error', reject);
    probe.listen(0, '127.0.0.1', () => {
      const { port } = probe.address();
      probe.close(() => resolve(port));
    });
  });
}

function waitForOutput(child, pattern, label, timeoutMs = 15_000) {
  return new Promise((resolve, reject) => {
    let buffer = '';
    const timer = setTimeout(() => reject(new Error(`Timed out waiting for ${label}`)), timeoutMs);
    const onData = (chunk) => {
      buffer += chunk;
      const match = buffer.match(pattern);
      if (match) {
        clearTimeout(timer);
        resolve(match);
      }
    };
    child.stdout?.on('data', onData);
    child.stderr?.on('data', onData);
    child.once('exit', (code) => reject(new Error(`${label}: process exited (${code})\n${buffer}`)));
  });
}

class Cdp {
  constructor(url) {
    this.ws = new WebSocket(url);
    this.nextId = 1;
    this.pending = new Map();
    this.listeners = [];
    this.ready = new Promise((resolve, reject) => {
      this.ws.onopen = resolve;
      this.ws.onerror = reject;
    });
    this.ws.onmessage = ({ data }) => {
      const message = JSON.parse(data);
      if (message.id && this.pending.has(message.id)) {
        const { resolve, reject } = this.pending.get(message.id);
        this.pending.delete(message.id);
        if (message.error) reject(new Error(message.error.message));
        else resolve(message.result);
      } else if (message.method) {
        for (const listener of this.listeners) listener(message);
      }
    };
  }

  send(method, params = {}, sessionId) {
    const id = this.nextId++;
    this.ws.send(JSON.stringify({ id, method, params, sessionId }));
    return new Promise((resolve, reject) => this.pending.set(id, { resolve, reject }));
  }

  on(listener) {
    this.listeners.push(listener);
  }
}

class Page {
  constructor(cdp, sessionId, label) {
    this.cdp = cdp;
    this.sessionId = sessionId;
    this.label = label;
    this.logs = [];
    cdp.on((message) => {
      if (message.sessionId !== sessionId) return;
      if (message.method === 'Runtime.consoleAPICalled') {
        const text = message.params.args.map((arg) => arg.value ?? arg.description ?? '').join(' ');
        this.logs.push(`[${message.params.type}] ${text}`);
      } else if (message.method === 'Runtime.exceptionThrown') {
        this.logs.push(`[exception] ${message.params.exceptionDetails.exception?.description ?? message.params.exceptionDetails.text}`);
      }
    });
  }

  static async open(cdp, url, label) {
    const { browserContextId } = await cdp.send('Target.createBrowserContext');
    const { targetId } = await cdp.send('Target.createTarget', { url: 'about:blank', browserContextId });
    const { sessionId } = await cdp.send('Target.attachToTarget', { targetId, flatten: true });
    const page = new Page(cdp, sessionId, label);
    await page.send('Runtime.enable');
    await page.send('Page.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 800, deviceScaleFactor: 1, mobile: false });
    await page.send('Page.navigate', { url });
    await page.waitFor('document.readyState === "complete" && !!document.querySelector("#share-btn")', 'page load');
    return page;
  }

  send(method, params) {
    return this.cdp.send(method, params, this.sessionId);
  }

  async eval(expression) {
    const { result, exceptionDetails } = await this.send('Runtime.evaluate', {
      expression,
      awaitPromise: true,
      returnByValue: true,
      userGesture: true,
    });
    if (exceptionDetails) throw new Error(`${this.label}: ${exceptionDetails.exception?.description ?? exceptionDetails.text}`);
    return result.value;
  }

  async waitFor(expression, label, timeoutMs = 15_000) {
    const deadline = Date.now() + timeoutMs;
    let last;
    while (Date.now() < deadline) {
      last = await this.eval(`(() => { try { return ${expression}; } catch { return false; } })()`);
      if (last) return last;
      await sleep(150);
    }
    throw new Error(`${this.label}: timed out waiting for ${label}`);
  }

  async mouse(type, x, y) {
    await this.send('Input.dispatchMouseEvent', { type, x, y, button: 'left', buttons: type === 'mouseReleased' ? 0 : 1, clickCount: 1 });
  }

  dumpLogs() {
    if (this.logs.length) console.log(`--- ${this.label} console ---\n${this.logs.slice(-30).join('\n')}`);
  }
}

async function startHosting(host) {
  await host.eval(`document.querySelector('#share-btn').click()`);
  return host.waitFor(
    `(() => {
      const code = document.querySelector('#host-code')?.textContent ?? '';
      if (!document.querySelector('#host').hidden && /^\\d{4}-\\d{4}-\\d{4}$/.test(code)) return { code };
      const error = document.querySelector('#share-hint').textContent;
      return error ? { error } : false;
    })()`,
    'support code',
    20_000,
  );
}

async function run() {
  const browser = BROWSERS.find((candidate) => existsSync(candidate));
  if (!browser) throw new Error('No Chrome/Edge found. Set CHROME=/path/to/chrome.');

  const port = await freePort();
  const server = spawn(process.execPath, ['server.js'], { cwd: ROOT, env: { ...process.env, PORT: String(port), HOST: '127.0.0.1' } });
  children.push(server);
  await waitForOutput(server, /Local:\s+(\S+)/, 'server');
  const base = `http://localhost:${port}`;
  console.log(`Server:  ${base}`);

  profileDir = await mkdtemp(path.join(tmpdir(), 'dexolink-e2e-'));
  const chrome = spawn(browser, [
    '--headless=new',
    '--remote-debugging-port=0',
    `--user-data-dir=${profileDir}`,
    '--no-first-run',
    '--no-default-browser-check',
    '--use-fake-ui-for-media-stream',
    '--use-fake-device-for-media-stream',
    '--auto-select-desktop-capture-source=Entire screen',
    '--auto-accept-this-tab-capture',
    '--allow-http-screen-capture',
    '--autoplay-policy=no-user-gesture-required',
    'about:blank',
  ]);
  children.push(chrome);
  const [, wsUrl] = await waitForOutput(chrome, /DevTools listening on (ws:\/\/\S+)/, 'Chrome DevTools');
  console.log(`Browser: ${path.basename(browser)}`);

  const cdp = new Cdp(wsUrl);
  await cdp.ready;

  let source = process.argv.includes('--canvas') ? 'canvas' : 'getDisplayMedia';
  let host = await Page.open(cdp, source === 'canvas' ? `${base}/?testSource=canvas` : `${base}/`, 'host');
  let started = await startHosting(host);
  if (started.error && source !== 'canvas') {
    console.log(`INFO  getDisplayMedia unavailable in headless Chrome here: "${started.error}" — using ?testSource=canvas`);
    source = 'canvas';
    host = await Page.open(cdp, `${base}/?testSource=canvas`, 'host');
    started = await startHosting(host);
  }
  if (!check(Boolean(started.code), 'host started sharing and got a 4-4-4 support code', started.code ?? started.error)) return;
  console.log(`INFO  capture source: ${source}`);
  check(await host.eval(`document.querySelector('#code-timer').textContent.startsWith('Expires in')`), 'code countdown is shown');

  await host.eval(`window.__inputs = []; addEventListener('dexolink:remote-input', (e) => __inputs.push(e.detail));`);

  const viewer = await Page.open(cdp, `${base}/`, 'viewer');
  const badCode = await viewer.eval(`(async () => {
    document.querySelector('#code-input').value = '0000-0000-0001';
    document.querySelector('#code-connect').click();
    await new Promise((r) => setTimeout(r, 600));
    return document.querySelector('#code-error').textContent;
  })()`);
  check(/not valid/.test(badCode), 'wrong code is rejected with a generic error', badCode);
  await sleep(600); // let the per-IP backoff from the failed attempt pass

  await viewer.eval(`(() => {
    document.querySelector('#code-input').value = ${JSON.stringify(started.code)};
    document.querySelector('#viewer-name').value = 'E2E Viewer';
    document.querySelector('#code-connect').click();
  })()`);
  await viewer.waitFor(`!document.querySelector('#viewer').hidden`, 'viewer screen');
  check(/accept/.test(await viewer.eval(`document.querySelector('#stage-text').textContent`)), 'viewer waits for host approval');

  await host.waitFor(`document.querySelector('#join-dialog').open`, 'join request dialog');
  check(await host.eval(`document.querySelector('#join-name').textContent === 'E2E Viewer'`), 'host is asked to allow "E2E Viewer"');
  await host.eval(`document.querySelector('#join-allow').click()`);

  await viewer.waitFor(`document.querySelector('#remote-video').videoWidth > 0`, 'remote video frames', 20_000);
  const size = await viewer.eval(`(() => { const v = document.querySelector('#remote-video'); return v.videoWidth + 'x' + v.videoHeight; })()`);
  check(true, 'viewer video has frames', size);
  const t0 = await viewer.eval(`document.querySelector('#remote-video').currentTime`);
  await sleep(1500);
  const t1 = await viewer.eval(`document.querySelector('#remote-video').currentTime`);
  check(t1 > t0, 'viewer video currentTime advances', `${t0.toFixed(2)}s -> ${t1.toFixed(2)}s`);

  await host.waitFor(`!document.querySelector('#share-banner').hidden`, 'sharing banner');
  check(await host.eval(`document.title.startsWith('● Sharing')`), 'host title shows sharing indicator', await host.eval('document.title'));
  check(await host.eval(`document.querySelector('#banner-viewer').textContent === 'E2E Viewer'`), 'red banner names the viewer');

  await viewer.waitFor(`document.querySelector('#tb-safety').textContent.length > 0`, 'viewer safety code');
  const hostSafety = await host.eval(`document.querySelector('#host-safety').textContent`);
  const viewerSafety = await viewer.eval(`document.querySelector('#tb-safety').textContent.replace('Safety ', '')`);
  check(/^\d{3} \d{3}$/.test(hostSafety) && hostSafety === viewerSafety, 'safety codes match on both sides', `${hostSafety} / ${viewerSafety}`);

  const liveStats = (selector) => `(() => { const t = document.querySelector('${selector}').textContent; return /\\d+ fps · [1-9][\\d.]* (k|M)bps/.test(t) && t; })()`;
  check(true, 'adaptive quality controller reports sender stats', await host.waitFor(liveStats('#host-stats'), 'host stream stats'));
  check(true, 'viewer toolbar shows live stats', await viewer.waitFor(liveStats('#tb-stats'), 'viewer stats'));
  check(/Not available/.test(await host.eval(`document.querySelector('#host-native').textContent`)), 'native helper absent is reported quietly');

  await viewer.waitFor(`!document.querySelector('#tb-control').classList.contains('blocked')`, 'host control permission');
  await viewer.eval(`document.querySelector('#tb-control').click()`);
  const box = await viewer.eval(`(() => { const r = document.querySelector('#remote-video').getBoundingClientRect(); return { x: r.left + r.width / 2, y: r.top + r.height / 2 }; })()`);
  await viewer.mouse('mouseMoved', box.x - 40, box.y - 20);
  await viewer.mouse('mouseMoved', box.x, box.y);
  await viewer.mouse('mousePressed', box.x, box.y);
  await viewer.mouse('mouseReleased', box.x, box.y);
  await host.waitFor(`__inputs.some((m) => m.t === 'down')`, 'pointer events on host');
  const move = await host.eval(`__inputs.filter((m) => m.t === 'move').pop()`);
  check(Boolean(move) && Math.abs(move.x - 0.5) < 0.02 && Math.abs(move.y - 0.5) < 0.02,
    'data-channel pointer move reaches host with normalized coords', move ? `x=${move.x.toFixed(3)} y=${move.y.toFixed(3)}` : 'none');
  check(await host.eval(`__inputs.some((m) => m.t === 'down' && m.button === 0) && __inputs.some((m) => m.t === 'up')`), 'click (down/up) reaches host');

  for (const key of ['h', 'i']) {
    await viewer.send('Input.dispatchKeyEvent', { type: 'keyDown', key, code: `Key${key.toUpperCase()}`, text: key });
    await viewer.send('Input.dispatchKeyEvent', { type: 'keyUp', key, code: `Key${key.toUpperCase()}` });
  }
  await host.waitFor(`document.querySelector('#typing-log').textContent.includes('hi')`, 'remote typing');
  check(true, 'keystrokes appear in host "Remote typing" panel');

  await viewer.eval(`(() => {
    document.querySelector('#tb-clip').click();
    document.querySelector('#clip-out').value = 'hello from viewer';
    document.querySelector('#clip-send').click();
  })()`);
  await host.waitFor(`document.querySelector('#incoming-clip-text').value === 'hello from viewer'`, 'clipboard on host');
  check(true, 'viewer clipboard text arrives on host');

  await host.eval(`(() => {
    document.querySelector('#host-clip-text').value = 'hello from host';
    document.querySelector('#host-clip-send').click();
  })()`);
  await viewer.waitFor(`document.querySelector('#clip-in').value === 'hello from host'`, 'clipboard on viewer');
  check(true, 'host clipboard text arrives on viewer');

  await host.eval(`document.querySelector('#allow-control').click()`);
  await viewer.waitFor(`document.querySelector('#tb-control').classList.contains('blocked')`, 'control revoked on viewer');
  const before = await host.eval(`__inputs.length`);
  await viewer.mouse('mouseMoved', box.x + 30, box.y + 30);
  await sleep(400);
  check(await host.eval(`__inputs.length`) === before, 'revoking control stops input on the host');

  await viewer.eval(`document.querySelector('#tb-end').click()`);
  await host.waitFor(`document.querySelector('#share-banner').hidden`, 'host notices disconnect', 8000);
  check(true, 'viewer disconnect ends the session on the host');
  const newCode = await host.waitFor(`(() => { const c = document.querySelector('#host-code').textContent; return c !== ${JSON.stringify(started.code)} && /^\\d{4}-\\d{4}-\\d{4}$/.test(c) && c; })()`, 'fresh code');
  check(Boolean(newCode), 'host gets a fresh one-time code', newCode);

  const reuse = await viewer.eval(`(async () => {
    await new Promise((r) => setTimeout(r, 300));
    document.querySelector('#code-input').value = ${JSON.stringify(started.code)};
    document.querySelector('#code-connect').click();
    await new Promise((r) => setTimeout(r, 800));
    return document.querySelector('#code-error').textContent;
  })()`);
  check(/not valid|Too many/.test(reuse), 'used code cannot be reused', reuse);

  await host.eval(`document.querySelector('#stop-btn').click()`);
  await host.waitFor(`!document.querySelector('#home').hidden`, 'host back on dashboard');
  check(await host.eval(`document.title === 'DexoLink Remote'`), 'stop sharing returns host to dashboard');

  // Saved device + PIN flow
  await host.eval(`(() => {
    document.querySelector('[data-mode="device"]').click();
    document.querySelector('#device-name').value = 'E2E Workstation';
    document.querySelector('#device-pin').value = '482913';
    document.querySelector('#share-btn').click();
  })()`);
  await host.waitFor(`!document.querySelector('#host').hidden && !document.querySelector('#device-box').hidden`, 'device session');
  await viewer.waitFor(`[...document.querySelectorAll('.device-name')].some((n) => n.textContent === 'E2E Workstation')`, 'device in list', 10_000);
  await sleep(1500);
  const connectWithPin = (pin) => viewer.eval(`(async () => {
    const item = [...document.querySelectorAll('.device')].find((d) => d.querySelector('.device-name').textContent === 'E2E Workstation');
    if (item.querySelector('.pin-form').hidden) item.querySelector('.device-row').click();
    item.querySelector('.pin-form input').value = '${pin}';
    item.querySelector('.pin-form button').click();
    await new Promise((r) => setTimeout(r, 900));
    return document.querySelector('#viewer').hidden ? item.querySelector('.error').textContent : 'joined';
  })()`);
  const wrongPin = await connectWithPin('111111');
  check(/not valid/.test(wrongPin), 'wrong PIN is rejected', wrongPin);
  await sleep(1200);
  check(await connectWithPin('482913') === 'joined', 'correct PIN connects to the saved device');
  await viewer.waitFor(`document.querySelector('#remote-video').videoWidth > 0`, 'device video frames', 20_000);
  check(true, 'saved-device session streams video');
  await host.eval(`document.querySelector('#kick-btn').click()`);
  await viewer.waitFor(`!document.querySelector('#home').hidden`, 'viewer kicked to dashboard', 8000);
  check(true, 'host can kick the viewer');
  await sleep(1200);
  check(await connectWithPin('482913') === 'joined', 'PIN works again while the host tab stays open');
  await viewer.waitFor(`document.querySelector('#remote-video').videoWidth > 0`, 'device video frames again', 20_000);
  await host.eval(`document.querySelector('#banner-stop').click()`);
  await viewer.waitFor(`!document.querySelector('#home').hidden`, 'viewer returns home when host stops', 8000);
  check(true, 'host "Stop sharing" ends the session for the viewer');
  await viewer.waitFor(`![...document.querySelectorAll('.device-name')].some((n) => n.textContent === 'E2E Workstation')`, 'device removed', 10_000);
  check(true, 'device disappears from the list after the host stops');

  const exceptions = [...host.logs, ...viewer.logs].filter((line) => line.startsWith('[exception]'));
  check(exceptions.length === 0, 'no uncaught page exceptions', exceptions[0]);

  if (failures || process.env.E2E_LOGS) {
    host.dumpLogs();
    viewer.dumpLogs();
  }
}

async function cleanup() {
  for (const child of children) child.kill('SIGTERM');
  await sleep(300);
  if (profileDir) await rm(profileDir, { recursive: true, force: true }).catch(() => {});
}

try {
  await run();
} catch (err) {
  failures += 1;
  console.log(`FAIL  ${err.message}`);
} finally {
  await cleanup();
}
console.log(failures ? `\n${failures} check(s) failed.` : '\nAll checks passed.');
process.exit(failures ? 1 : 0);
