export const ICE_SERVERS = [{ urls: 'stun:stun.l.google.com:19302' }];

export function createPeer() {
  return new RTCPeerConnection({ iceServers: ICE_SERVERS, bundlePolicy: 'max-bundle' });
}

function fingerprintOf(sdp = '') {
  const match = sdp.match(/^a=fingerprint:(\S+) (\S+)/im);
  return match ? `${match[1].toLowerCase()} ${match[2].toUpperCase()}` : '';
}

// Both peers hash the same pair of DTLS fingerprints, so the codes match
// only if nobody in the middle swapped certificates during signaling.
export async function safetyCode(pc) {
  const prints = [fingerprintOf(pc.localDescription?.sdp), fingerprintOf(pc.remoteDescription?.sdp)];
  if (prints.some((print) => !print)) return null;
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(prints.sort().join('\n')));
  const value = new DataView(digest).getUint32(0) % 1_000_000;
  const digits = String(value).padStart(6, '0');
  return `${digits.slice(0, 3)} ${digits.slice(3)}`;
}

export function preferCodecs(transceiver) {
  const capabilities = RTCRtpReceiver.getCapabilities?.('video');
  if (!capabilities || !transceiver.setCodecPreferences) return;
  const rank = ({ mimeType }) => {
    if (/vp9/i.test(mimeType)) return 0;
    if (/h264/i.test(mimeType)) return 1;
    if (/rtx|red|ulpfec|flexfec/i.test(mimeType)) return 3;
    return 2;
  };
  try {
    transceiver.setCodecPreferences([...capabilities.codecs].sort((a, b) => rank(a) - rank(b)));
  } catch {
    // Browser keeps its default order.
  }
}

// Fires onRestart when ICE stays broken; gives up after a few attempts.
export function watchIce(pc, { onRestart, onGiveUp, onState }) {
  let timer = null;
  let restarts = 0;
  const schedule = (delay) => {
    if (timer) return;
    timer = setTimeout(() => {
      timer = null;
      if (!['disconnected', 'failed'].includes(pc.iceConnectionState)) return;
      if (restarts >= 4) return onGiveUp();
      restarts += 1;
      onRestart();
      schedule(10_000);
    }, delay);
  };
  pc.addEventListener('iceconnectionstatechange', () => {
    const state = pc.iceConnectionState;
    onState?.(state);
    if (state === 'connected' || state === 'completed') {
      restarts = 0;
      clearTimeout(timer);
      timer = null;
    } else if (state === 'failed') {
      clearTimeout(timer);
      timer = null;
      schedule(0);
    } else if (state === 'disconnected') {
      schedule(3000);
    }
  });
  return () => clearTimeout(timer);
}

function selectedPair(report) {
  let pair = null;
  report.forEach((stat) => {
    if (stat.type === 'transport' && stat.selectedCandidatePairId) pair = report.get(stat.selectedCandidatePairId);
  });
  if (!pair) report.forEach((stat) => {
    if (stat.type === 'candidate-pair' && stat.nominated && stat.state === 'succeeded') pair = stat;
  });
  return pair;
}

export class InboundStats {
  constructor(pc) {
    this.pc = pc;
    this.previous = null;
  }

  async sample() {
    const report = await this.pc.getStats();
    let video = null;
    report.forEach((stat) => {
      if (stat.type === 'inbound-rtp' && stat.kind === 'video') video = stat;
    });
    if (!video) return null;
    const pair = selectedPair(report);
    const now = video.timestamp;
    let kbps = 0;
    let loss = 0;
    if (this.previous) {
      const seconds = (now - this.previous.timestamp) / 1000;
      kbps = seconds > 0 ? ((video.bytesReceived - this.previous.bytes) * 8) / 1000 / seconds : 0;
      const lost = (video.packetsLost ?? 0) - this.previous.lost;
      const got = (video.packetsReceived ?? 0) - this.previous.received;
      loss = lost + got > 0 ? lost / (lost + got) : 0;
    }
    this.previous = { timestamp: now, bytes: video.bytesReceived, lost: video.packetsLost ?? 0, received: video.packetsReceived ?? 0 };
    return {
      width: video.frameWidth || 0,
      height: video.frameHeight || 0,
      fps: Math.round(video.framesPerSecond || 0),
      kbps: Math.round(kbps),
      rtt: pair?.currentRoundTripTime != null ? Math.round(pair.currentRoundTripTime * 1000) : null,
      loss,
      relayed: pair ? report.get(pair.localCandidateId)?.candidateType === 'relay' : false,
    };
  }
}

const MODES = {
  sharp: {
    degradationPreference: 'maintain-resolution',
    contentHint: 'detail',
    maxBitrate: 6_000_000,
    ladder: [
      { maxFramerate: 30, scale: 1 },
      { maxFramerate: 20, scale: 1 },
      { maxFramerate: 12, scale: 1 },
      { maxFramerate: 6, scale: 1 },
      { maxFramerate: 5, scale: 1.5 },
    ],
  },
  smooth: {
    degradationPreference: 'maintain-framerate',
    contentHint: 'motion',
    maxBitrate: 8_000_000,
    ladder: [
      { maxFramerate: 60, scale: 1 },
      { maxFramerate: 30, scale: 1.5 },
      { maxFramerate: 30, scale: 2 },
      { maxFramerate: 24, scale: 3 },
    ],
  },
};

const MIN_BITRATE = 250_000;

// Rides on top of WebRTC's own congestion control: caps the encoder to the
// estimated bandwidth and walks a quality ladder on loss or latency.
export class QualityController {
  constructor(pc, sender, track, onStats) {
    this.pc = pc;
    this.sender = sender;
    this.track = track;
    this.onStats = onStats;
    this.mode = 'sharp';
    this.level = 0;
    this.goodStreak = 0;
    this.bitrate = MODES.sharp.maxBitrate;
    this.previous = null;
  }

  start() {
    this.apply();
    this.timer = setInterval(() => this.tick().catch(() => {}), 1000);
  }

  stop() {
    clearInterval(this.timer);
  }

  setMode(mode) {
    if (!MODES[mode] || mode === this.mode) return;
    this.mode = mode;
    this.level = 0;
    this.goodStreak = 0;
    this.bitrate = MODES[mode].maxBitrate;
    this.apply();
  }

  async apply() {
    const mode = MODES[this.mode];
    const step = mode.ladder[this.level];
    if (this.track.readyState === 'live') this.track.contentHint = mode.contentHint;
    const params = this.sender.getParameters();
    if (!params.encodings?.length) return;
    params.degradationPreference = mode.degradationPreference;
    Object.assign(params.encodings[0], {
      maxBitrate: Math.round(this.bitrate),
      maxFramerate: step.maxFramerate,
      scaleResolutionDownBy: step.scale,
    });
    try {
      await this.sender.setParameters(params);
    } catch {
      delete params.degradationPreference;
      await this.sender.setParameters(params).catch(() => {});
    }
  }

  async tick() {
    const report = await this.sender.getStats();
    let outbound = null;
    let remote = null;
    report.forEach((stat) => {
      if (stat.type === 'outbound-rtp' && stat.kind === 'video') outbound = stat;
      if (stat.type === 'remote-inbound-rtp' && stat.kind === 'video') remote = stat;
    });
    if (!outbound) return;

    const pair = selectedPair(await this.pc.getStats());
    const available = pair?.availableOutgoingBitrate;
    const rtt = remote?.roundTripTime ?? pair?.currentRoundTripTime ?? 0;
    const loss = remote?.fractionLost ?? 0;
    let kbps = 0;
    if (this.previous) {
      const seconds = (outbound.timestamp - this.previous.timestamp) / 1000;
      kbps = seconds > 0 ? ((outbound.bytesSent - this.previous.bytes) * 8) / 1000 / seconds : 0;
    }
    this.previous = { timestamp: outbound.timestamp, bytes: outbound.bytesSent };

    const mode = MODES[this.mode];
    let changed = false;
    if (available) {
      const target = Math.min(mode.maxBitrate, Math.max(MIN_BITRATE, available * 0.9));
      if (Math.abs(target - this.bitrate) / this.bitrate > 0.15) {
        this.bitrate = target;
        changed = true;
      }
    }

    const congested = loss > 0.08 || rtt > 0.35;
    if (congested && this.level < mode.ladder.length - 1) {
      this.level += 1;
      this.goodStreak = 0;
      changed = true;
    } else if (!congested && loss < 0.02 && rtt < 0.2) {
      this.goodStreak += 1;
      if (this.goodStreak >= 5 && this.level > 0) {
        this.level -= 1;
        this.goodStreak = 0;
        changed = true;
      }
    } else {
      this.goodStreak = 0;
    }
    if (changed) await this.apply();

    this.onStats?.({
      width: outbound.frameWidth || 0,
      height: outbound.frameHeight || 0,
      fps: Math.round(outbound.framesPerSecond || 0),
      kbps: Math.round(kbps),
      rtt: Math.round(rtt * 1000),
      loss,
      mode: this.mode,
      limitedBy: outbound.qualityLimitationReason,
    });
  }
}

export function describeStats(stats) {
  if (!stats) return '';
  const parts = [];
  if (stats.width) parts.push(`${stats.width}×${stats.height}`);
  parts.push(`${stats.fps} fps`);
  parts.push(stats.kbps >= 1000 ? `${(stats.kbps / 1000).toFixed(1)} Mbps` : `${stats.kbps} kbps`);
  if (stats.rtt != null) parts.push(`${stats.rtt} ms`);
  return parts.join(' · ');
}
