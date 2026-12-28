import { $, showView, setTitle, toast, formatCode, formatDuration, readClipboard, copyText } from './ui.js';
import { api, SignalChannel } from './signal.js';
import { createPeer, preferCodecs, safetyCode, watchIce, QualityController, describeStats } from './rtc.js';
import { Overlay } from './overlay.js';
import { NativeBridge } from './bridge.js';

const MAX_CLIP = 10_000;
const MAX_LOG = 5_000;

const DISPLAY_OPTIONS = {
  video: { frameRate: { ideal: 30, max: 60 } },
  audio: true,
  surfaceSwitching: 'include',
  selfBrowserSurface: 'exclude',
  systemAudio: 'include',
};

export const canShareScreen = () => Boolean(navigator.mediaDevices?.getDisplayMedia) || useTestSource();

function useTestSource() {
  return new URLSearchParams(location.search).get('testSource') === 'canvas';
}

function captureScreen() {
  return useTestSource() ? testPattern() : navigator.mediaDevices.getDisplayMedia(DISPLAY_OPTIONS);
}

// Synthetic moving picture for automated tests; only reachable via ?testSource=canvas.
function testPattern() {
  const canvas = document.createElement('canvas');
  canvas.width = 1280;
  canvas.height = 720;
  const ctx = canvas.getContext('2d');
  const started = performance.now();
  const timer = setInterval(() => {
    const t = (performance.now() - started) / 1000;
    ctx.fillStyle = '#0d1530';
    ctx.fillRect(0, 0, 1280, 720);
    ctx.fillStyle = '#4f7cff';
    ctx.fillRect(640 + Math.sin(t * 2) * 500 - 60, 300, 120, 120);
    ctx.fillStyle = '#fff';
    ctx.font = '48px system-ui, sans-serif';
    ctx.fillText(`DexoLink test source  ${t.toFixed(1)}s`, 60, 100);
  }, 33);
  const stream = canvas.captureStream(30);
  stream.getVideoTracks()[0].addEventListener('ended', () => clearInterval(timer));
  return Promise.resolve(stream);
}

const isUnit = (v) => typeof v === 'number' && v >= 0 && v <= 1;
const clampDelta = (v) => (Number.isFinite(v) ? Math.max(-5000, Math.min(5000, v)) : 0);

export class HostSession {
  constructor({ mode, name, pin, askFirst }, onExit) {
    this.options = { mode, name, pin, askFirst };
    this.onExit = onExit;
    this.events = new AbortController();
    this.pendingCandidates = [];
    this.allowControl = true;
    this.viewerName = null;
    this.overlay = new Overlay($('#host-overlay'), $('#host-preview'));
    this.bridge = new NativeBridge((status) => {
      $('#host-native').textContent = status === 'available'
        ? 'Available — input is forwarded to the DexoLink helper'
        : status === 'checking' ? 'Checking…' : 'Not available (browser-only mode)';
    });
  }

  async start() {
    this.stream = await captureScreen();
    this.videoTrack = this.stream.getVideoTracks()[0];
    this.videoTrack.contentHint = 'detail';
    this.videoTrack.addEventListener('ended', () => this.stop('You stopped sharing your screen.'));

    let session;
    try {
      session = await api('/api/host', this.options);
    } catch (err) {
      this.stream.getTracks().forEach((track) => track.stop());
      throw err;
    }
    this.mode = session.mode;
    this.signal = new SignalChannel(session.token, {
      onMessage: (message) => this.onMessage(message),
      onStatus: (status) => this.onChannelStatus(status),
      onGone: () => this.stop('The session ended on the server. Share again to continue.'),
    });
    this.signal.open();

    this.bindUi();
    this.renderIdle();
    $('#host-preview').srcObject = this.stream;
    $('#code-box').hidden = this.mode !== 'code';
    $('#device-box').hidden = this.mode !== 'device';
    $('#device-title').textContent = session.name;
    $('#typing-log').textContent = '';
    $('#incoming-clip').hidden = true;
    if (this.mode === 'code') this.showCode(session);
    showView('host');
    this.bridge.detect();
  }

  bindUi() {
    const on = (selector, type, handler) => $(selector).addEventListener(type, handler, { signal: this.events.signal });
    on('#stop-btn', 'click', () => this.stop());
    on('#banner-stop', 'click', () => this.stop());
    on('#kick-btn', 'click', () => this.kick());
    on('#new-code', 'click', () => this.requestCode());
    on('#copy-code', 'click', () => this.code && copyText(this.code));
    on('#allow-control', 'change', (event) => this.setAllowControl(event.target.checked));
    on('#join-allow', 'click', () => this.decide(true));
    on('#join-deny', 'click', () => this.decide(false));
    on('#join-dialog', 'cancel', (event) => {
      event.preventDefault();
      this.decide(false);
    });
    on('#typing-clear', 'click', () => ($('#typing-log').textContent = ''));
    on('#incoming-copy', 'click', () => copyText($('#incoming-clip-text').value, $('#incoming-clip-text')));
    on('#host-clip-send', 'click', () => this.sendClipboard($('#host-clip-text').value));
    on('#host-clip-read', 'click', async () => {
      const text = await readClipboard();
      if (text == null) return toast('The browser blocked clipboard access. Paste into the box and press Send text.', 'warn');
      $('#host-clip-text').value = text;
      this.sendClipboard(text);
    });
    window.addEventListener('pagehide', () => this.signal?.leave(), { signal: this.events.signal });
    $('#allow-control').checked = this.allowControl;
  }

  // ---------- support code ----------

  showCode({ code, ttlMs }) {
    this.code = code;
    const expiresAt = Date.now() + ttlMs;
    $('#host-code').textContent = formatCode(code);
    $('#host-code').classList.remove('expired');
    clearInterval(this.codeTimer);
    const tick = () => {
      const left = expiresAt - Date.now();
      if (left <= 0) return this.codeExpired();
      $('#code-timer').textContent = `Expires in ${formatDuration(left)}`;
    };
    tick();
    this.codeTimer = setInterval(tick, 1000);
  }

  codeExpired() {
    clearInterval(this.codeTimer);
    this.code = null;
    $('#host-code').classList.add('expired');
    $('#code-timer').textContent = 'Expired — get a new code';
  }

  codeInUse() {
    clearInterval(this.codeTimer);
    this.code = null;
    $('#host-code').classList.add('expired');
    $('#code-timer').textContent = 'Code used';
  }

  async requestCode() {
    if (this.mode !== 'code' || this.stopped) return;
    try {
      this.showCode(await this.signal.request('/api/host/code'));
    } catch (err) {
      toast(err.message, 'error');
    }
  }

  // ---------- signaling ----------

  onChannelStatus(status) {
    if (this.pc || this.viewerName) return;
    if (status === 'reconnecting') $('#host-status').textContent = 'Reconnecting to server…';
    if (status === 'online') this.renderIdle();
  }

  onMessage(message) {
    switch (message.type) {
      case 'join-request':
        this.viewerName = message.name;
        if (this.mode === 'code') this.codeInUse();
        $('#join-name').textContent = message.name;
        $('#join-dialog').showModal();
        $('#host-status').textContent = `${message.name} is asking to connect`;
        document.title = '(1) Connection request — DexoLink Remote';
        break;
      case 'join-cancelled':
        $('#join-dialog').close();
        toast('The connection request timed out.', 'warn');
        this.resetViewer();
        break;
      case 'viewer-joined':
        this.viewerName = message.name;
        if (this.mode === 'code') this.codeInUse();
        this.startPeer().catch((err) => {
          console.warn('Could not start the connection', err);
          this.endPeer('lost');
        });
        break;
      case 'signal':
        this.onPeerSignal(message.data).catch((err) => console.warn('Signal handling failed', err));
        break;
      case 'peer-left':
        this.endPeer(message.reason === 'timeout' ? 'lost' : 'left');
        break;
      case 'code-expired':
        this.codeExpired();
        break;
    }
  }

  async decide(allow) {
    $('#join-dialog').close();
    try {
      await this.signal.request('/api/host/decide', { allow });
    } catch (err) {
      toast(err.message, 'error');
    }
    if (!allow) this.resetViewer();
  }

  async onPeerSignal(data) {
    const pc = this.pc;
    if (!pc) return;
    if (data.type === 'answer' && typeof data.sdp === 'string') {
      await pc.setRemoteDescription({ type: 'answer', sdp: data.sdp });
      for (const candidate of this.pendingCandidates.splice(0)) await pc.addIceCandidate(candidate).catch(() => {});
    } else if (data.type === 'candidate' && data.candidate) {
      if (pc.remoteDescription) await pc.addIceCandidate(data.candidate).catch(() => {});
      else this.pendingCandidates.push(data.candidate);
    } else if (data.type === 'restart') {
      this.restartIce();
    }
  }

  // ---------- peer connection ----------

  async startPeer() {
    this.endPeer(null);
    $('#host-status').textContent = `Connecting to ${this.viewerName}…`;
    const pc = createPeer();
    this.pc = pc;
    this.pendingCandidates = [];

    for (const track of this.stream.getTracks()) {
      const transceiver = pc.addTransceiver(track, { direction: 'sendonly', streams: [this.stream] });
      if (track.kind === 'video') {
        preferCodecs(transceiver);
        this.sender = transceiver.sender;
      }
    }

    const channel = pc.createDataChannel('control', { ordered: true });
    this.channel = channel;
    channel.onopen = () => this.sendToViewer({ t: 'hello', control: this.allowControl, mode: this.quality?.mode ?? 'sharp' });
    channel.onmessage = (event) => this.onInput(event.data);
    channel.onclose = () => {
      if (this.pc === pc) this.endPeer('left');
    };

    pc.onicecandidate = ({ candidate }) => {
      if (candidate) this.signal.send({ type: 'candidate', candidate: candidate.toJSON() }).catch(() => {});
    };
    pc.onconnectionstatechange = () => this.onPeerState(pc);
    this.stopIceWatch = watchIce(pc, {
      onRestart: () => this.restartIce(),
      onGiveUp: () => this.endPeer('lost'),
      onState: (state) => {
        if (state === 'disconnected' || state === 'failed') $('#host-status').textContent = 'Connection unstable — reconnecting…';
      },
    });
    this.quality = new QualityController(pc, this.sender, this.videoTrack, (stats) => {
      $('#host-stats').textContent = `${describeStats(stats)} · ${stats.mode === 'smooth' ? 'Smooth' : 'Sharp'}`;
    });

    await pc.setLocalDescription(await pc.createOffer());
    await this.signal.send({ type: 'offer', sdp: pc.localDescription.sdp }).catch(() => this.endPeer('lost'));
  }

  async restartIce() {
    const pc = this.pc;
    if (!pc || pc.signalingState !== 'stable') return;
    pc.restartIce();
    await pc.setLocalDescription(await pc.createOffer({ iceRestart: true }));
    await this.signal.send({ type: 'offer', sdp: pc.localDescription.sdp }).catch(() => {});
  }

  async onPeerState(pc) {
    if (pc !== this.pc) return;
    if (pc.connectionState === 'connected') {
      $('#host-status').textContent = `Connected to ${this.viewerName}`;
      $('#banner-viewer').textContent = this.viewerName;
      $('#share-banner').hidden = false;
      $('#kick-btn').disabled = false;
      setTitle('● Sharing');
      $('#host-safety').textContent = (await safetyCode(pc)) ?? '—';
      if (!this.qualityStarted) {
        this.qualityStarted = true;
        this.quality.start();
      }
    } else if (pc.connectionState === 'failed') {
      $('#host-status').textContent = 'Connection failed — retrying…';
    }
  }

  endPeer(reason) {
    const hadViewer = Boolean(this.pc || this.viewerName);
    if (this.pc) {
      const pc = this.pc;
      this.pc = null;
      this.quality?.stop();
      this.stopIceWatch?.();
      this.channel?.close();
      pc.close();
    }
    this.channel = null;
    this.qualityStarted = false;
    if (reason === null || !hadViewer || this.stopped) return;
    const name = this.viewerName;
    this.resetViewer();
    if (reason === 'left') toast(`${name ?? 'The viewer'} disconnected.`);
    if (reason === 'lost') toast('Connection to the viewer was lost.', 'warn');
  }

  resetViewer() {
    if ($('#join-dialog').open) $('#join-dialog').close();
    this.viewerName = null;
    this.overlay.clear();
    this.renderIdle();
    if (this.mode === 'code') this.requestCode();
  }

  renderIdle() {
    $('#share-banner').hidden = true;
    $('#kick-btn').disabled = true;
    $('#host-status').textContent = this.mode === 'code' ? 'Waiting for someone to enter the code' : 'Online — waiting for someone to connect';
    $('#host-safety').textContent = '—';
    $('#host-stats').textContent = '—';
    setTitle('Ready to share');
  }

  async kick() {
    this.sendToViewer({ t: 'bye', reason: 'kicked' });
    await this.signal.request('/api/host/kick').catch(() => {});
    this.endPeer('kicked');
    toast('Viewer disconnected.');
  }

  setAllowControl(allowed) {
    this.allowControl = allowed;
    if (!allowed) {
      this.overlay.cursor = null;
      this.overlay.wake();
    }
    this.sendToViewer({ t: 'control', allowed });
  }

  sendToViewer(message) {
    if (this.channel?.readyState === 'open') this.channel.send(JSON.stringify(message));
  }

  sendClipboard(text) {
    if (!text) return toast('Nothing to send.', 'warn');
    if (this.channel?.readyState !== 'open') return toast('No viewer is connected.', 'warn');
    this.sendToViewer({ t: 'clipboard', text: text.slice(0, MAX_CLIP) });
    toast('Sent to the viewer.', 'success', 2000);
  }

  // ---------- remote input ----------

  onInput(raw) {
    if (typeof raw !== 'string' || raw.length > MAX_CLIP * 2) return;
    let m;
    try {
      m = JSON.parse(raw);
    } catch {
      return;
    }
    const point = isUnit(m.x) && isUnit(m.y);
    const control = this.allowControl;

    switch (m.t) {
      case 'move':
        if (!control || !point) return;
        this.overlay.setCursor(m.x, m.y, this.viewerName);
        this.bridge.send({ type: 'pointer', x: m.x, y: m.y });
        break;
      case 'down':
      case 'up':
        if (!control || !point) return;
        if (m.t === 'down') this.overlay.ripple(m.x, m.y);
        this.bridge.send({ type: 'button', button: m.button | 0, down: m.t === 'down', x: m.x, y: m.y });
        break;
      case 'wheel':
        if (!control || !point) return;
        this.bridge.send({ type: 'wheel', x: m.x, y: m.y, dx: clampDelta(m.dx), dy: clampDelta(m.dy) });
        break;
      case 'key':
        if (!control || typeof m.key !== 'string') return;
        if (m.down) this.logKey(m);
        this.bridge.send({
          type: 'key', key: m.key, code: String(m.code ?? ''), down: Boolean(m.down),
          alt: Boolean(m.alt), ctrl: Boolean(m.ctrl), meta: Boolean(m.meta), shift: Boolean(m.shift),
        });
        break;
      case 'text':
        if (!control || typeof m.text !== 'string') return;
        this.appendTyping(m.text.slice(0, MAX_CLIP));
        this.bridge.send({ type: 'text', text: m.text.slice(0, MAX_CLIP) });
        break;
      case 'laser':
        if (point) this.overlay.laser(m.x, m.y);
        break;
      case 'mark':
        if (point) this.overlay.ripple(m.x, m.y, 'mark');
        break;
      case 'clipboard':
        if (typeof m.text !== 'string') return;
        $('#incoming-clip-text').value = m.text.slice(0, MAX_CLIP);
        $('#incoming-clip').hidden = false;
        toast(`${this.viewerName ?? 'The viewer'} sent clipboard text.`);
        break;
      case 'quality':
        if (m.mode !== 'sharp' && m.mode !== 'smooth') return;
        this.quality?.setMode(m.mode);
        this.sendToViewer({ t: 'quality', mode: m.mode });
        break;
      case 'bye':
        this.endPeer('left');
        break;
      default:
        return;
    }
    window.dispatchEvent(new CustomEvent('dexolink:remote-input', { detail: m }));
  }

  logKey({ key, ctrl, meta, alt }) {
    if ((ctrl || meta || alt) && key.length === 1) {
      const combo = [ctrl && 'Ctrl', alt && 'Alt', meta && '⌘', key.toUpperCase()].filter(Boolean).join('+');
      return this.appendTyping(`[${combo}]`);
    }
    if (key.length === 1) return this.appendTyping(key);
    if (key === 'Enter') return this.appendTyping('\n');
    if (key === 'Tab') return this.appendTyping('\t');
    if (key === 'Backspace') {
      const log = $('#typing-log');
      log.textContent = log.textContent.slice(0, -1);
      return;
    }
    if (!['Shift', 'Control', 'Alt', 'Meta', 'CapsLock'].includes(key)) this.appendTyping(`[${key}]`);
  }

  appendTyping(text) {
    const log = $('#typing-log');
    log.textContent = (log.textContent + text).slice(-MAX_LOG);
    log.scrollTop = log.scrollHeight;
  }

  // ---------- teardown ----------

  stop(message) {
    if (this.stopped) return;
    this.stopped = true;
    this.sendToViewer({ t: 'bye', reason: 'stopped' });
    this.endPeer(null);
    this.signal?.leave();
    this.stream?.getTracks().forEach((track) => track.stop());
    this.bridge.close();
    this.events.abort();
    clearInterval(this.codeTimer);
    if ($('#join-dialog').open) $('#join-dialog').close();
    $('#host-preview').srcObject = null;
    this.overlay.clear();
    setTitle();
    this.onExit(message);
  }
}
