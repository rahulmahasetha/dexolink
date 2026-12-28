export async function api(path, body) {
  const options = body === undefined
    ? { cache: 'no-store' }
    : { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) };
  let res;
  try {
    res = await fetch(path, options);
  } catch {
    throw Object.assign(new Error('Cannot reach the DexoLink Remote server.'), { status: 0 });
  }
  const data = await res.json().catch(() => ({}));
  if (!res.ok) {
    throw Object.assign(new Error(data.error || `Request failed (${res.status}).`), {
      status: res.status,
      retryAfter: data.retryAfter,
    });
  }
  return data;
}

const STALE_AFTER_MS = 40_000;

// Server-Sent Events down, POST up. Outgoing messages are chained so
// they arrive in order (an ICE candidate must never overtake its offer).
export class SignalChannel {
  constructor(token, { onMessage, onStatus, onGone }) {
    this.token = token;
    this.onMessage = onMessage;
    this.onStatus = onStatus;
    this.onGone = onGone;
    this.outbox = Promise.resolve();
    this.closed = false;
  }

  open() {
    this.connect();
    this.watchdog = setInterval(() => {
      if (Date.now() - this.lastActivity > STALE_AFTER_MS) this.reconnect();
    }, 5000);
  }

  connect() {
    this.lastActivity = Date.now();
    const source = new EventSource(`/api/events?token=${encodeURIComponent(this.token)}`);
    this.source = source;
    source.onopen = () => {
      this.lastActivity = Date.now();
      this.onStatus?.('online');
    };
    source.onmessage = (event) => {
      this.lastActivity = Date.now();
      let message;
      try {
        message = JSON.parse(event.data);
      } catch {
        return;
      }
      if (message.type !== 'ping' && message.type !== 'ready') this.onMessage(message);
    };
    source.onerror = () => {
      if (this.closed || source !== this.source) return;
      this.onStatus?.('reconnecting');
      if (source.readyState === EventSource.CLOSED) this.checkSession();
    };
  }

  reconnect() {
    if (this.closed) return;
    this.source?.close();
    this.connect();
  }

  async checkSession() {
    try {
      await api('/api/session', { token: this.token });
      setTimeout(() => this.reconnect(), 1500);
    } catch (err) {
      if (err.status === 401) {
        this.close();
        this.onGone?.();
      } else {
        setTimeout(() => this.reconnect(), 3000);
      }
    }
  }

  send(data) {
    const next = this.outbox.then(() => api('/api/signal', { token: this.token, data }));
    this.outbox = next.catch(() => {});
    return next;
  }

  request(path, extra = {}) {
    return api(path, { token: this.token, ...extra });
  }

  leave() {
    const body = JSON.stringify({ token: this.token });
    if (!navigator.sendBeacon?.('/api/leave', new Blob([body], { type: 'application/json' }))) {
      fetch('/api/leave', { method: 'POST', body, keepalive: true, headers: { 'Content-Type': 'application/json' } }).catch(() => {});
    }
    this.close();
  }

  close() {
    this.closed = true;
    clearInterval(this.watchdog);
    this.source?.close();
  }
}
