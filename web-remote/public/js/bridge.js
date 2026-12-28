// Optional native helper that can turn remote input into real OS events.
// Browsers cannot do that on their own; without a helper this stays inert.
const NATIVE_URL = 'ws://127.0.0.1:52845/remote-input';

export class NativeBridge {
  constructor(onChange) {
    this.onChange = onChange;
    this.target = null;
    this.status = 'checking';
  }

  async detect(timeoutMs = 1200) {
    const injected = window.DexoLinkBridge;
    if (injected && (typeof injected.send === 'function' || typeof injected.postMessage === 'function')) {
      const deliver = (typeof injected.send === 'function' ? injected.send : injected.postMessage).bind(injected);
      this.target = { send: deliver, close() {} };
      return this.setStatus('available');
    }
    const socket = await new Promise((resolve) => {
      let ws;
      try {
        ws = new WebSocket(NATIVE_URL);
      } catch {
        return resolve(null);
      }
      const timer = setTimeout(() => {
        ws.close();
        resolve(null);
      }, timeoutMs);
      ws.onopen = () => {
        clearTimeout(timer);
        resolve(ws);
      };
      ws.onerror = () => {
        clearTimeout(timer);
        resolve(null);
      };
    });
    if (!socket) return this.setStatus('unavailable');
    socket.onclose = () => {
      if (this.target === socket) {
        this.target = null;
        this.setStatus('unavailable');
      }
    };
    socket.onerror = null;
    this.target = socket;
    this.setStatus('available');
  }

  setStatus(status) {
    this.status = status;
    this.onChange?.(status);
  }

  send(event) {
    if (!this.target) return;
    try {
      this.target.send(JSON.stringify(event));
    } catch {
      // Helper went away mid-session; the next close event updates status.
    }
  }

  close() {
    const target = this.target;
    this.target = null;
    target?.close();
  }
}
