import { $, showView, setTitle, toast, readClipboard, copyText, setPressed } from './ui.js';
import { api, SignalChannel } from './signal.js';
import { createPeer, safetyCode, watchIce, InboundStats, describeStats } from './rtc.js';
import { Overlay, normalizedPoint } from './overlay.js';

const MAX_CLIP = 10_000;
const IDLE_MS = 3000;
const MAX_ZOOM = 5;

const isTyping = (target) => target instanceof HTMLElement && (target.isContentEditable || /^(INPUT|TEXTAREA|SELECT)$/.test(target.tagName));
const distance = (a, b) => Math.hypot(a.x - b.x, a.y - b.y);

export class ViewerSession {
  constructor(onExit) {
    this.onExit = onExit;
    this.events = new AbortController();
    this.video = $('#remote-video');
    this.overlay = new Overlay($('#viewer-overlay'), this.video);
    this.pendingCandidates = [];
    this.controlMode = false;
    this.laserMode = false;
    this.hostAllowsControl = false;
    this.muted = false;
    this.view = { scale: 1, tx: 0, ty: 0 };
  }

  async join(credentials, name) {
    const res = await api('/api/join', { ...credentials, name });
    this.hostName = res.hostName;
    this.signal = new SignalChannel(res.token, {
      onMessage: (message) => this.onMessage(message),
      onStatus: (status) => {
        if (status === 'reconnecting' && !this.pc) this.setDot('warn');
      },
      onGone: () => this.end('The session is no longer available.'),
    });
    this.signal.open();

    this.resetUi();
    this.bindToolbar();
    this.bindInput();
    showView('viewer');
    this.showStage(res.pending ? `Waiting for ${res.hostName} to accept…` : 'Connecting…');
    setTitle('Connecting');
  }

  resetUi() {
    $('#tb-host').textContent = this.hostName;
    $('#tb-stats').textContent = '—';
    $('#tb-safety').textContent = '';
    $('#clip-panel').hidden = true;
    $('#clip-in-box').hidden = true;
    $('#unmute').hidden = true;
    $('#toolbar').classList.remove('collapsed', 'idle', 'moved');
    $('#toolbar').style.left = $('#toolbar').style.top = '';
    this.setDot('warn');
    this.updateModeButtons();
    this.applyView();
  }

  // ---------- signaling ----------

  onMessage(message) {
    switch (message.type) {
      case 'approved':
        this.showStage('Connecting…');
        break;
      case 'denied':
        this.end(message.reason === 'timeout' ? 'The host did not answer in time.' : 'The host declined your request.');
        break;
      case 'signal':
        this.onPeerSignal(message.data).catch((err) => console.warn('Signal handling failed', err));
        break;
      case 'peer-left':
        this.end(message.reason === 'kicked' ? 'The host disconnected you.' : 'The host stopped sharing.');
        break;
    }
  }

  async onPeerSignal(data) {
    if (data.type === 'offer' && typeof data.sdp === 'string') {
      if (!this.pc) this.createPeer();
      const pc = this.pc;
      await pc.setRemoteDescription({ type: 'offer', sdp: data.sdp });
      for (const candidate of this.pendingCandidates.splice(0)) await pc.addIceCandidate(candidate).catch(() => {});
      await pc.setLocalDescription(await pc.createAnswer());
      await this.signal.send({ type: 'answer', sdp: pc.localDescription.sdp });
    } else if (data.type === 'candidate' && data.candidate) {
      if (this.pc?.remoteDescription) await this.pc.addIceCandidate(data.candidate).catch(() => {});
      else this.pendingCandidates.push(data.candidate);
    }
  }

  createPeer() {
    const pc = createPeer();
    this.pc = pc;
    pc.ontrack = ({ streams, track }) => {
      const stream = streams[0] ?? new MediaStream([track]);
      if (this.video.srcObject !== stream) {
        this.video.srcObject = stream;
        this.play();
      }
    };
    pc.ondatachannel = ({ channel }) => this.setupChannel(channel);
    pc.onicecandidate = ({ candidate }) => {
      if (candidate) this.signal.send({ type: 'candidate', candidate: candidate.toJSON() }).catch(() => {});
    };
    pc.onconnectionstatechange = () => this.onPeerState();
    this.stopIceWatch = watchIce(pc, {
      onRestart: () => this.signal.send({ type: 'restart' }).catch(() => {}),
      onGiveUp: () => this.end('The connection was lost.'),
      onState: (state) => {
        if (state === 'disconnected' || state === 'failed') {
          this.setDot('warn');
          this.showStage('Connection interrupted — reconnecting…');
        } else if (state === 'connected' || state === 'completed') {
          this.setDot('ok');
          if (this.video.readyState >= 2) this.hideStage();
        }
      },
    });
    const stats = new InboundStats(pc);
    this.statsTimer = setInterval(async () => {
      const sample = await stats.sample().catch(() => null);
      if (sample) $('#tb-stats').textContent = describeStats(sample) + (sample.relayed ? ' · relay' : '');
    }, 1000);
  }

  async onPeerState() {
    const pc = this.pc;
    if (!pc) return;
    if (pc.connectionState === 'connected') {
      this.setDot('ok');
      setTitle(`Viewing ${this.hostName}`);
      const code = await safetyCode(pc);
      $('#tb-safety').textContent = code ? `Safety ${code}` : '';
    }
  }

  play() {
    this.video.muted = this.muted;
    this.video.play().catch(() => {
      this.video.muted = true;
      $('#unmute').hidden = false;
      this.video.play().catch(() => {});
    });
  }

  setupChannel(channel) {
    this.channel = channel;
    channel.onmessage = (event) => this.onHostMessage(event.data);
    channel.onclose = () => {
      if (!this.ended) this.end('The host stopped sharing.');
    };
  }

  onHostMessage(raw) {
    let m;
    try {
      m = JSON.parse(raw);
    } catch {
      return;
    }
    switch (m.t) {
      case 'hello':
        this.hostAllowsControl = Boolean(m.control);
        this.qualityMode = m.mode === 'smooth' ? 'smooth' : 'sharp';
        this.updateModeButtons();
        break;
      case 'control':
        this.hostAllowsControl = Boolean(m.allowed);
        if (!this.hostAllowsControl && this.controlMode) {
          this.controlMode = false;
          toast('The host turned off remote control.', 'warn');
        } else if (this.hostAllowsControl) {
          toast('The host allowed remote control.');
        }
        this.updateModeButtons();
        break;
      case 'clipboard':
        if (typeof m.text !== 'string') return;
        $('#clip-in').value = m.text.slice(0, MAX_CLIP);
        $('#clip-in-box').hidden = false;
        $('#clip-panel').hidden = false;
        setPressed($('#tb-clip'), true);
        toast(`${this.hostName} sent clipboard text.`);
        break;
      case 'quality':
        this.qualityMode = m.mode === 'smooth' ? 'smooth' : 'sharp';
        this.updateModeButtons();
        break;
      case 'bye':
        this.end(m.reason === 'kicked' ? 'The host disconnected you.' : 'The host stopped sharing.');
        break;
    }
  }

  send(message) {
    if (this.channel?.readyState === 'open') this.channel.send(JSON.stringify(message));
  }

  get controlActive() {
    return this.controlMode && this.hostAllowsControl && this.channel?.readyState === 'open';
  }

  // ---------- toolbar ----------

  bindToolbar() {
    const signal = this.events.signal;
    const on = (selector, type, handler) => $(selector).addEventListener(type, handler, { signal });

    on('#tb-control', 'click', () => {
      if (!this.hostAllowsControl) return toast('The host has not allowed remote control.', 'warn');
      this.controlMode = !this.controlMode;
      if (this.controlMode) this.laserMode = false;
      this.updateModeButtons();
      $('#stage').focus();
    });
    on('#tb-laser', 'click', () => {
      this.laserMode = !this.laserMode;
      if (this.laserMode) this.controlMode = false;
      this.updateModeButtons();
    });
    on('#tb-clip', 'click', () => {
      const panel = $('#clip-panel');
      panel.hidden = !panel.hidden;
      setPressed($('#tb-clip'), !panel.hidden);
    });
    on('#clip-close', 'click', () => {
      $('#clip-panel').hidden = true;
      setPressed($('#tb-clip'), false);
    });
    on('#clip-send', 'click', () => this.sendClipboard($('#clip-out').value));
    on('#clip-read', 'click', async () => {
      const text = await readClipboard();
      if (text == null) return toast('The browser blocked clipboard access. Paste into the box and press Send text.', 'warn');
      $('#clip-out').value = text;
      this.sendClipboard(text);
    });
    on('#clip-copy', 'click', () => copyText($('#clip-in').value, $('#clip-in')));
    on('#tb-quality', 'click', () => this.send({ t: 'quality', mode: this.qualityMode === 'smooth' ? 'sharp' : 'smooth' }));
    on('#tb-mute', 'click', () => this.setMuted(!this.video.muted));
    on('#unmute', 'click', () => this.setMuted(false));
    on('#tb-full', 'click', () => this.toggleFullscreen());
    on('#tb-end', 'click', () => this.end('You disconnected.'));
    on('#tb-collapse', 'click', () => this.toggleToolbar());
    document.addEventListener('fullscreenchange', () => this.onFullscreenChange(), { signal });
    window.addEventListener('pagehide', () => this.signal?.leave(), { signal });

    this.bindToolbarDrag();
    this.bindAutoHide();
  }

  updateModeButtons() {
    const control = $('#tb-control');
    setPressed(control, this.controlMode);
    control.classList.toggle('blocked', !this.hostAllowsControl);
    control.title = this.hostAllowsControl ? 'Send your pointer and keyboard to the host' : 'The host has not allowed remote control';
    setPressed($('#tb-laser'), this.laserMode);
    $('#tb-quality-label').textContent = this.qualityMode === 'smooth' ? 'Smooth' : 'Sharp';
    $('#stage').classList.toggle('control', this.controlMode);
    $('#stage').classList.toggle('laser', this.laserMode);
    this.lockKeyboard();
  }

  setMuted(muted) {
    this.muted = muted;
    this.video.muted = muted;
    if (!muted) this.video.play().catch(() => {});
    $('#unmute').hidden = true;
    setPressed($('#tb-mute'), muted);
    $('#tb-mute-label').textContent = muted ? 'Unmute' : 'Mute';
  }

  toggleFullscreen() {
    if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
    else $('#viewer').requestFullscreen?.().catch(() => toast('Fullscreen is not available here.', 'warn'));
  }

  onFullscreenChange() {
    (document.fullscreenElement ?? document.body).append($('#toasts'));
    this.lockKeyboard();
  }

  // In fullscreen Chrome can hand us keys like Esc/Cmd+Tab while controlling.
  lockKeyboard() {
    if (!navigator.keyboard?.lock) return;
    if (document.fullscreenElement && this.controlMode) navigator.keyboard.lock().catch(() => {});
    else navigator.keyboard.unlock();
  }

  toggleToolbar() {
    const collapsed = $('#toolbar').classList.toggle('collapsed');
    $('#tb-collapse').setAttribute('aria-expanded', String(!collapsed));
  }

  bindToolbarDrag() {
    const toolbar = $('#toolbar');
    const handle = $('#tb-handle');
    let start = null;
    handle.addEventListener('pointerdown', (event) => {
      const rect = toolbar.getBoundingClientRect();
      start = { x: event.clientX - rect.left, y: event.clientY - rect.top };
      toolbar.classList.add('moved');
      handle.setPointerCapture(event.pointerId);
    }, { signal: this.events.signal });
    handle.addEventListener('pointermove', (event) => {
      if (!start) return;
      const maxX = window.innerWidth - toolbar.offsetWidth;
      const maxY = window.innerHeight - toolbar.offsetHeight;
      toolbar.style.left = `${Math.max(0, Math.min(maxX, event.clientX - start.x))}px`;
      toolbar.style.top = `${Math.max(0, Math.min(maxY, event.clientY - start.y))}px`;
    }, { signal: this.events.signal });
    const stop = () => (start = null);
    handle.addEventListener('pointerup', stop, { signal: this.events.signal });
    handle.addEventListener('pointercancel', stop, { signal: this.events.signal });
  }

  bindAutoHide() {
    const toolbar = $('#toolbar');
    let timer;
    const wake = () => {
      toolbar.classList.remove('idle');
      clearTimeout(timer);
      timer = setTimeout(() => {
        if (!toolbar.matches(':hover') && $('#clip-panel').hidden) toolbar.classList.add('idle');
      }, IDLE_MS);
    };
    for (const type of ['pointermove', 'pointerdown', 'keydown']) {
      $('#viewer').addEventListener(type, wake, { signal: this.events.signal });
    }
    wake();
  }

  sendClipboard(text) {
    if (!text) return toast('Nothing to send.', 'warn');
    if (this.channel?.readyState !== 'open') return toast('Not connected yet.', 'warn');
    this.send({ t: 'clipboard', text: text.slice(0, MAX_CLIP) });
    toast('Sent to the host.', 'success', 2000);
  }

  // ---------- pointer, keyboard, zoom ----------

  bindInput() {
    const signal = this.events.signal;
    const stage = $('#stage');
    const pointers = new Map();
    const pressed = new Map();
    let pinch = null;
    let pan = null;
    let pendingMove = null;
    let pendingWheel = null;
    let frameQueued = false;

    const flush = () => {
      frameQueued = false;
      if (pendingMove) {
        const { x, y, laser } = pendingMove;
        pendingMove = null;
        if (this.controlActive) this.send({ t: 'move', x, y });
        if (laser && this.laserMode) {
          this.send({ t: 'laser', x, y });
          this.overlay.laser(x, y);
        }
      }
      if (pendingWheel && this.controlActive) this.send({ t: 'wheel', ...pendingWheel });
      pendingWheel = null;
    };
    const queue = () => {
      if (!frameQueued) {
        frameQueued = true;
        requestAnimationFrame(flush);
      }
    };
    const point = (event) => normalizedPoint(this.video, event.clientX, event.clientY);
    const clamp01 = (v) => Math.min(1, Math.max(0, v));

    stage.addEventListener('pointerdown', (event) => {
      if (event.target.closest('button')) return;
      pointers.set(event.pointerId, { x: event.clientX, y: event.clientY });
      stage.setPointerCapture(event.pointerId);

      if (pointers.size === 2) {
        const [a, b] = [...pointers.values()];
        const box = stage.getBoundingClientRect();
        const mid = { x: (a.x + b.x) / 2 - box.left, y: (a.y + b.y) / 2 - box.top };
        pinch = {
          distance: distance(a, b) || 1,
          scale: this.view.scale,
          anchor: { x: (mid.x - this.view.tx) / this.view.scale, y: (mid.y - this.view.ty) / this.view.scale },
        };
        pan = null;
        return;
      }
      if (pinch) return;

      const p = point(event);
      if (p?.inside && this.controlActive) {
        event.preventDefault();
        stage.focus();
        const button = event.pointerType === 'mouse' ? event.button : 0;
        pressed.set(event.pointerId, button);
        this.send({ t: 'move', x: p.x, y: p.y });
        this.send({ t: 'down', x: p.x, y: p.y, button });
        this.overlay.ripple(p.x, p.y);
      } else if (p?.inside && this.laserMode) {
        this.send({ t: 'mark', x: p.x, y: p.y });
        this.overlay.ripple(p.x, p.y, 'mark');
      } else if (this.view.scale > 1) {
        pan = { x: event.clientX - this.view.tx, y: event.clientY - this.view.ty };
      }
    }, { signal });

    stage.addEventListener('pointermove', (event) => {
      if (pointers.has(event.pointerId)) pointers.set(event.pointerId, { x: event.clientX, y: event.clientY });
      if (pinch && pointers.size >= 2) {
        const [a, b] = [...pointers.values()];
        const box = stage.getBoundingClientRect();
        const mid = { x: (a.x + b.x) / 2 - box.left, y: (a.y + b.y) / 2 - box.top };
        const scale = Math.min(MAX_ZOOM, Math.max(1, pinch.scale * (distance(a, b) / pinch.distance)));
        this.view = { scale, tx: mid.x - pinch.anchor.x * scale, ty: mid.y - pinch.anchor.y * scale };
        this.applyView();
        return;
      }
      if (pan) {
        this.view.tx = event.clientX - pan.x;
        this.view.ty = event.clientY - pan.y;
        this.applyView();
        return;
      }
      const p = point(event);
      if (!p) return;
      const laserActive = this.laserMode && p.inside && (event.pointerType === 'mouse' || pointers.has(event.pointerId));
      if (!this.controlActive && !laserActive) return;
      if (!p.inside && !pressed.size) return;
      pendingMove = { x: clamp01(p.x), y: clamp01(p.y), laser: laserActive };
      queue();
    }, { signal });

    const release = (event) => {
      pointers.delete(event.pointerId);
      if (pinch) {
        if (pointers.size < 2) pinch = null;
        return;
      }
      pan = null;
      if (pressed.has(event.pointerId)) {
        const p = point(event);
        this.send({ t: 'up', x: clamp01(p?.x ?? 0), y: clamp01(p?.y ?? 0), button: pressed.get(event.pointerId) });
        pressed.delete(event.pointerId);
      }
    };
    stage.addEventListener('pointerup', release, { signal });
    stage.addEventListener('pointercancel', release, { signal });

    stage.addEventListener('wheel', (event) => {
      if (this.controlActive) {
        event.preventDefault();
        const p = point(event);
        if (!p?.inside) return;
        pendingWheel = {
          x: p.x,
          y: p.y,
          dx: (pendingWheel?.dx ?? 0) + event.deltaX,
          dy: (pendingWheel?.dy ?? 0) + event.deltaY,
        };
        queue();
      } else if (event.ctrlKey) {
        event.preventDefault();
        const box = stage.getBoundingClientRect();
        const at = { x: event.clientX - box.left, y: event.clientY - box.top };
        const scale = Math.min(MAX_ZOOM, Math.max(1, this.view.scale * Math.exp(-event.deltaY / 200)));
        const anchor = { x: (at.x - this.view.tx) / this.view.scale, y: (at.y - this.view.ty) / this.view.scale };
        this.view = { scale, tx: at.x - anchor.x * scale, ty: at.y - anchor.y * scale };
        this.applyView();
      }
    }, { signal, passive: false });

    stage.addEventListener('dblclick', () => {
      if (!this.controlActive && !this.laserMode) this.toggleFullscreen();
    }, { signal });
    stage.addEventListener('contextmenu', (event) => {
      if (this.controlActive) event.preventDefault();
    }, { signal });

    const onKey = (event) => {
      if (event.key === 'F9') {
        if (event.type === 'keydown') {
          event.preventDefault();
          this.toggleToolbar();
        }
        return;
      }
      if (!this.controlActive || isTyping(event.target)) return;
      if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'v') return;
      event.preventDefault();
      this.send({
        t: 'key',
        down: event.type === 'keydown',
        key: event.key,
        code: event.code,
        alt: event.altKey,
        ctrl: event.ctrlKey,
        meta: event.metaKey,
        shift: event.shiftKey,
      });
    };
    window.addEventListener('keydown', onKey, { signal });
    window.addEventListener('keyup', onKey, { signal });
    window.addEventListener('paste', (event) => {
      if (!this.controlActive || isTyping(event.target)) return;
      const text = event.clipboardData?.getData('text/plain');
      if (text) {
        event.preventDefault();
        this.send({ t: 'text', text: text.slice(0, MAX_CLIP) });
      }
    }, { signal });

    this.video.addEventListener('playing', () => this.hideStage(), { signal });
    this.video.addEventListener('waiting', () => this.showStage('Buffering…'), { signal });
  }

  applyView() {
    const stage = $('#stage');
    const { scale } = this.view;
    if (scale <= 1) {
      this.view = { scale: 1, tx: 0, ty: 0 };
    } else {
      const minX = stage.clientWidth * (1 - scale);
      const minY = stage.clientHeight * (1 - scale);
      this.view.tx = Math.min(0, Math.max(minX, this.view.tx));
      this.view.ty = Math.min(0, Math.max(minY, this.view.ty));
    }
    $('#stage-inner').style.transform = `translate(${this.view.tx}px, ${this.view.ty}px) scale(${this.view.scale})`;
    stage.classList.toggle('zoomed', this.view.scale > 1);
  }

  // ---------- status ----------

  showStage(text) {
    $('#stage-text').textContent = text;
    $('#stage-message').hidden = false;
  }

  hideStage() {
    $('#stage-message').hidden = true;
  }

  setDot(state) {
    $('#tb-dot').className = `dot ${state}`;
  }

  end(message) {
    if (this.ended) return;
    this.ended = true;
    this.send({ t: 'bye' });
    this.signal?.leave();
    clearInterval(this.statsTimer);
    this.stopIceWatch?.();
    this.channel?.close();
    this.pc?.close();
    this.pc = null;
    this.events.abort();
    navigator.keyboard?.unlock?.();
    if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
    this.video.srcObject = null;
    this.overlay.clear();
    this.view = { scale: 1, tx: 0, ty: 0 };
    this.applyView();
    setTitle();
    this.onExit(message);
  }
}
