const TRAIL_MS = 900;
const RIPPLE_MS = 650;
const MARK_MS = 1600;

// Where the video picture actually sits inside its element (object-fit: contain).
export function contentRect(video, width, height) {
  const vw = video.videoWidth;
  const vh = video.videoHeight;
  if (!vw || !vh || !width || !height) return { x: 0, y: 0, width, height };
  const scale = Math.min(width / vw, height / vh);
  const w = vw * scale;
  const h = vh * scale;
  return { x: (width - w) / 2, y: (height - h) / 2, width: w, height: h };
}

// Maps a client-space point to 0..1 coordinates on the video picture.
export function normalizedPoint(video, clientX, clientY) {
  const box = video.getBoundingClientRect();
  const rect = contentRect(video, box.width, box.height);
  if (!rect.width || !rect.height) return null;
  const x = (clientX - box.left - rect.x) / rect.width;
  const y = (clientY - box.top - rect.y) / rect.height;
  return { x, y, inside: x >= 0 && x <= 1 && y >= 0 && y <= 1 };
}

export class Overlay {
  constructor(canvas, video) {
    this.canvas = canvas;
    this.video = video;
    this.ctx = canvas.getContext('2d');
    this.trail = [];
    this.ripples = [];
    this.cursor = null;
    this.running = false;
    new ResizeObserver(() => this.wake()).observe(canvas);
    video.addEventListener('resize', () => this.wake());
  }

  laser(x, y) {
    this.trail.push({ x, y, t: performance.now() });
    this.wake();
  }

  ripple(x, y, kind = 'click') {
    this.ripples.push({ x, y, kind, t: performance.now() });
    this.wake();
  }

  setCursor(x, y, label) {
    this.cursor = { x, y, label };
    this.wake();
  }

  clear() {
    this.trail = [];
    this.ripples = [];
    this.cursor = null;
    this.wake();
  }

  wake() {
    if (this.running) return;
    this.running = true;
    requestAnimationFrame(() => this.frame());
  }

  frame() {
    const { canvas, ctx } = this;
    const dpr = window.devicePixelRatio || 1;
    const width = canvas.clientWidth;
    const height = canvas.clientHeight;
    if (canvas.width !== Math.round(width * dpr) || canvas.height !== Math.round(height * dpr)) {
      canvas.width = Math.round(width * dpr);
      canvas.height = Math.round(height * dpr);
    }
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, width, height);

    const rect = contentRect(this.video, width, height);
    const toPx = (p) => [rect.x + p.x * rect.width, rect.y + p.y * rect.height];
    const now = performance.now();

    this.trail = this.trail.filter((p) => now - p.t < TRAIL_MS);
    this.ripples = this.ripples.filter((r) => now - r.t < (r.kind === 'mark' ? MARK_MS : RIPPLE_MS));

    this.drawTrail(toPx, now);
    for (const ripple of this.ripples) this.drawRipple(ripple, toPx, now);
    if (this.cursor) this.drawCursor(toPx(this.cursor), this.cursor.label);

    if (this.trail.length || this.ripples.length) {
      requestAnimationFrame(() => this.frame());
    } else {
      this.running = false;
    }
  }

  drawTrail(toPx, now) {
    const { ctx, trail } = this;
    if (!trail.length) return;
    ctx.lineCap = 'round';
    ctx.lineJoin = 'round';
    ctx.shadowColor = 'rgba(255, 40, 60, 0.9)';
    ctx.shadowBlur = 12;
    for (let i = 1; i < trail.length; i += 1) {
      const age = (now - trail[i].t) / TRAIL_MS;
      ctx.strokeStyle = `rgba(255, 60, 80, ${1 - age})`;
      ctx.lineWidth = 6 * (1 - age) + 1;
      ctx.beginPath();
      ctx.moveTo(...toPx(trail[i - 1]));
      ctx.lineTo(...toPx(trail[i]));
      ctx.stroke();
    }
    const [hx, hy] = toPx(trail[trail.length - 1]);
    ctx.fillStyle = 'rgba(255, 80, 100, 0.95)';
    ctx.beginPath();
    ctx.arc(hx, hy, 6, 0, Math.PI * 2);
    ctx.fill();
    ctx.shadowBlur = 0;
  }

  drawRipple(ripple, toPx, now) {
    const { ctx } = this;
    const [x, y] = toPx(ripple);
    if (ripple.kind === 'mark') {
      const age = (now - ripple.t) / MARK_MS;
      ctx.strokeStyle = `rgba(255, 196, 0, ${1 - age})`;
      ctx.fillStyle = `rgba(255, 196, 0, ${0.18 * (1 - age)})`;
      ctx.lineWidth = 3;
      ctx.beginPath();
      ctx.arc(x, y, 34, 0, Math.PI * 2);
      ctx.fill();
      ctx.stroke();
      return;
    }
    const age = (now - ripple.t) / RIPPLE_MS;
    ctx.strokeStyle = `rgba(80, 140, 255, ${1 - age})`;
    ctx.lineWidth = 3;
    ctx.beginPath();
    ctx.arc(x, y, 6 + age * 26, 0, Math.PI * 2);
    ctx.stroke();
  }

  drawCursor([x, y], label) {
    const { ctx } = this;
    ctx.save();
    ctx.translate(x, y);
    ctx.fillStyle = '#4f7cff';
    ctx.strokeStyle = '#fff';
    ctx.lineWidth = 1.5;
    ctx.beginPath();
    ctx.moveTo(0, 0);
    ctx.lineTo(0, 18);
    ctx.lineTo(4.5, 14);
    ctx.lineTo(8, 21);
    ctx.lineTo(11, 19.5);
    ctx.lineTo(7.5, 12.5);
    ctx.lineTo(13, 12.5);
    ctx.closePath();
    ctx.fill();
    ctx.stroke();
    if (label) {
      ctx.font = '600 11px system-ui, sans-serif';
      const width = ctx.measureText(label).width + 10;
      ctx.fillStyle = '#4f7cff';
      ctx.beginPath();
      ctx.roundRect(14, 18, width, 18, 9);
      ctx.fill();
      ctx.fillStyle = '#fff';
      ctx.fillText(label, 19, 31);
    }
    ctx.restore();
  }
}
