# DexoLink Remote

Browser-to-browser remote screen viewing for DexoLink, similar to Chrome Remote Desktop's support mode.
Nothing to install on either side: one computer shares its screen from a browser tab, another
browser (desktop or phone) watches it, points at things, types messages and swaps clipboard text.

- **Zero dependencies.** `server.js` is a single Node file using only built-in modules. No `npm install`, no build step, no CDN.
- **Peer-to-peer and end-to-end encrypted.** Video, audio and control data go directly between the browsers over WebRTC (DTLS-SRTP + an encrypted data channel). The server only introduces the two browsers.
- **Two ways to connect:** one-time 12-digit support codes, or a named "saved device" protected by a 6-digit PIN.

## Run it

```sh
cd web-remote
node server.js
```

It prints the local and LAN URLs, e.g. `http://localhost:8080` and `http://192.168.1.20:8080`.

| Env var | Default | Purpose |
| --- | --- | --- |
| `PORT` | `8080` | Listen port (`0` = random free port) |
| `HOST` | `0.0.0.0` | Bind address |
| `HTTPS_CERT`, `HTTPS_KEY` | `./cert.pem`, `./key.pem` | Serve HTTPS when both files exist |
| `CODE_TTL_MS` | `300000` | Support-code lifetime (shorten for testing) |
| `LOCKOUT_MS` | `900000` | Lockout after 5 failed attempts (doubles on each repeat lockout) |
| `BACKOFF_BASE_MS` | `500` | Delay after a failed attempt, doubling with each failure |

Requires Node 18+ (tested with Node 24).

## Try it in two windows

**Support code**

1. Window A: open `http://localhost:8080`, keep **One-time code** selected, click **Share this screen** and pick a screen, window or tab.
2. Window A shows a code like `1234-5678-9012` with a 5-minute countdown. Click **Copy**.
3. Window B (another window or profile): paste it into **Enter support code**, type a name, click **Connect**.
4. Window A asks "*name* wants to see your screen". Click **Allow**. Window B shows the screen.
5. Check that the **safety code** in window B's toolbar matches the one in window A.

**Saved device (PIN)**

1. Window A: choose **Saved device**, enter a name and a 6-digit PIN, click **Share this screen**.
2. Window B: the device appears under **Connect to my devices**. Click it, enter the PIN, **Connect**.
3. Disconnect and reconnect as often as you like. The device stays available until window A's tab is closed or sharing is stopped.

Tip: sharing a *tab* or *window* that isn't the viewer window avoids the infinite-mirror effect when testing on one machine.

## Using it on a phone or another computer (HTTPS)

Browsers only allow screen capture and clipboard access on secure origins. `localhost` counts as secure;
`http://192.168.x.x` does not. To use the LAN URL:

```sh
./scripts/make-cert.sh            # self-signed cert for localhost + this machine's LAN IPs
./scripts/make-cert.sh 10.0.0.5   # add extra IPs if needed; --force to regenerate
node server.js                    # now prints https:// URLs
```

Open the `https://<lan-ip>:8080` URL on the other device and accept the self-signed certificate warning once.
Phones and tablets can view, control and annotate, but mobile browsers can't share their own screen.

Across different networks the browsers find each other via public STUN (`stun.l.google.com:19302`).
Networks with strict/symmetric NATs need a TURN relay, which is not included. On the same LAN no
STUN or internet access is needed.

## Features

**Sharing (host)**
- One-click **Share this screen** (`getDisplayMedia`) with screen/window/tab choice, surface switching, and system/tab audio where the browser supports it.
- Prominent red pulsing banner "*Your screen is being shared with …*", a big **Stop sharing** button, and a `● Sharing` tab title while someone is watching.
- **Ask before allowing** (on by default for codes): approve or deny each viewer. Requests time out after 60 s.
- **Allow remote control** toggle (on by default, revocable at any time) and **Disconnect viewer**.
- Live preview showing the viewer's cursor, click ripples, laser trail and highlight marks.
- **Remote typing** panel with what the viewer types; clipboard text from the viewer with one-click **Copy**; **Send my clipboard** to the viewer.
- Using the browser's own "Stop sharing" bar ends the session for both sides.

**Viewing**
- Full-window video (`object-fit: contain` on black), real fullscreen by double-click or toolbar.
- Floating toolbar: drag it by its handle, collapse it (**F9**), it fades out when idle.
- **Control** (pointer moves at up to display refresh rate, clicks, wheel, keys), **Laser** (trail + click-to-highlight, drawn on both screens), **Clipboard**, **Sharp/Smooth** quality, **Mute**, **Fullscreen**, **Disconnect**.
- Live stats: resolution, fps, bitrate, round-trip time, plus the safety code.
- Pinch-zoom and pan on touch screens (Ctrl+scroll / trackpad pinch on desktop).
- In Control mode, pasting (Ctrl/⌘+V) sends the pasted text as typed text.

**Adaptive quality**
WebRTC's congestion control does the heavy lifting; on top of that the host samples `getStats()` every second
(available outgoing bitrate, loss, RTT, fps) and adjusts the encoder's `maxBitrate`, `maxFramerate` and
`scaleResolutionDownBy`. **Sharp** mode (default) uses `contentHint = 'detail'` and
`degradationPreference = 'maintain-resolution'`, so text stays crisp and frame rate drops first;
**Smooth** uses `'motion'` / `'maintain-framerate'` and lowers resolution instead. VP9, then H.264, are preferred when available.

**Robustness**
ICE restarts when the connection drops, Server-Sent Events reconnect automatically with the session token,
heartbeats detect dead connections, and the server removes sessions whose browser has gone away.
Leaving on either side ends the session on both.

## Security model

**What the server sees:** that a host exists, its device name, the viewer's display name, IP addresses,
and the WebRTC session descriptions/ICE candidates (network addresses and the DTLS certificate fingerprints).

**What the server never sees:** screen video, audio, pointer/keyboard input, typed text or clipboard contents.
These travel peer-to-peer inside DTLS-SRTP and an SCTP-over-DTLS data channel whose keys are negotiated
directly between the browsers.

**Safety code.** A malicious signaling server could try to man-in-the-middle by swapping the DTLS
fingerprints in the SDP. To detect that, both browsers take the two fingerprints from the local and remote
SDP, sort them, hash them with SHA-256 and show the first 6 digits as the safety code (host sidebar, viewer
toolbar). If the codes match when compared over the phone or in person, the encrypted connection goes
straight to the other browser. If they differ, disconnect.

**Authentication**
- Support codes: 12 random digits from Node's CSPRNG (10¹² possibilities), single use, expire after 5 minutes. The server keeps only an HMAC of each code and compares in constant time.
- PINs: never stored. The server keeps a salted scrypt hash for as long as the host tab is open and verifies in constant time (unknown devices run a dummy scrypt so timing doesn't reveal which IDs exist).
- Brute-force protection: per-IP **and** per-device failure counters with doubling delays between attempts (0.5 s, 1 s, 2 s, 4 s), a 15-minute lockout after 5 failures (doubling on repeat lockouts), plus a per-IP cap of 20 join attempts per minute. All failures return the same generic message.
- After authentication each browser gets a random 256-bit session token. The server only relays signaling between a host and the viewer it has admitted (and approved, if approval is on); everything else is rejected.
- A device accepts one viewer at a time.
- Pages are served with a strict Content-Security-Policy (no inline script, no third-party origins).

Trade-offs to know about: per-device lockouts mean someone guessing PINs can temporarily lock out the real owner;
device names in the "my devices" list are visible to anyone who can reach the server, so run it on a network
you trust or behind your own access control. Use HTTPS on anything other than localhost.

## Limitation: no real mouse/keyboard control

Web pages cannot move the operating system's pointer or press keys — no browser allows it. In Control mode the
viewer's pointer, clicks, scrolling and keystrokes are sent to the host browser, which shows them (cursor and
click ripples on the preview, keys in **Remote typing**) but cannot act on them. That is stated in the app too.

For real control, a native helper can pick the events up. The host page forwards every allowed input event, as
JSON, to whichever of these it finds:

1. `window.DexoLinkBridge.send(json)` (or `.postMessage(json)`) if a wrapper app injects it, or
2. a WebSocket at `ws://127.0.0.1:52845/remote-input`, probed once with a 1.2 s timeout.

Messages (coordinates are 0..1 relative to the shared surface):

```json
{"type":"pointer","x":0.5,"y":0.25}
{"type":"button","button":0,"down":true,"x":0.5,"y":0.25}
{"type":"wheel","x":0.5,"y":0.25,"dx":0,"dy":120}
{"type":"key","key":"a","code":"KeyA","down":true,"alt":false,"ctrl":false,"meta":false,"shift":false}
{"type":"text","text":"pasted text"}
```

The host sidebar shows **Native control: available / not available**. When the helper is absent nothing breaks
(the browser may log one failed WebSocket connection in the console). The helper itself is not part of this
folder. Note that Safari blocks `ws://` from HTTPS pages, and newer Chrome versions may ask for
"local network access" permission when the page is not served from localhost.

## Browser support

| | Share screen | System audio | View / control |
| --- | --- | --- | --- |
| Chrome / Edge (desktop) | Yes | Windows & ChromeOS: whole-screen audio. macOS & Linux: **tab audio only** (pick a tab and tick "Share tab audio") | Yes |
| Firefox (desktop) | Yes | No | Yes |
| Safari (macOS) | Yes | No | Yes |
| Mobile browsers | No | — | Yes (touch, pinch-zoom) |

On macOS the browser needs **System Settings → Privacy & Security → Screen Recording** permission to share
the whole screen or other apps' windows.

## Tests

```sh
node scripts/e2e.mjs            # real getDisplayMedia in headless Chrome
node scripts/e2e.mjs --canvas   # synthetic picture via ?testSource=canvas
```

The script starts the server on a free port, launches headless Chrome (or Edge; override with `CHROME=`)
through the DevTools protocol with fake media flags, and drives two isolated browser contexts:
support-code flow with approval, video frames arriving and advancing, matching safety codes, live stats,
pointer/click/keys over the data channel, clipboard both ways, control revocation, disconnect, code reuse,
and the saved-device PIN flow including kick, reconnect and stop. It exits non-zero on any failure.

`?testSource=canvas` replaces screen capture with an animated canvas. It exists only for automated tests.

## Files

```
server.js            static files + signaling (HTTP POST up, Server-Sent Events down)
public/index.html    dashboard, host and viewer screens
public/style.css
public/app.js        dashboard wiring
public/js/host.js    sharing side: capture, approval, peer connection, remote input
public/js/viewer.js  viewing side: video, toolbar, pointer/keyboard capture, zoom
public/js/rtc.js     peer connection helpers, safety code, stats, adaptive quality
public/js/signal.js  API calls and the SSE signaling channel
public/js/overlay.js cursor, laser and highlight drawing; letterbox-aware coordinates
public/js/bridge.js  optional native-helper bridge
public/js/ui.js      small DOM helpers
scripts/make-cert.sh self-signed HTTPS certificate
scripts/e2e.mjs      headless end-to-end test
```
