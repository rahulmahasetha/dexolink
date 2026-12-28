# DexoLink Protocol (v3)

## Overview
DexoLink runs a length-framed message protocol over a mutually authenticated TLS session (TLS 1.2 minimum, TLS 1.3 where both sides support it). Each device generates a self-signed ECDSA P-256 certificate on first launch (Android: AndroidKeyStore, macOS: Keychain). Certificates are not checked against any CA; instead the SHA-256 fingerprint of a peer's certificate is pinned when the devices pair, and later sessions from the same device id must present the same fingerprint or they are refused with `ERROR 4010`.

Plaintext TCP connections are not accepted by either app.

## Framing
`[4 bytes: Length] [Message Payload]`

- **Length**: 32-bit big-endian payload length (maximum 16 MB).
- **Payload**: either a JSON object (first byte `{`) or a binary frame (first byte `0x00`).

### Binary frames
Binary frames avoid base64 for bulk data. Byte 1 is the frame type.

File chunk (type `1`):
```
0x00 0x01 [2 bytes fileId length][fileId utf8][8 bytes offset][raw bytes]
```
Stream frame (type `2`):
```
0x00 0x02 [2 bytes streamId length][streamId utf8][8 bytes sequence][1 byte codec: 1=jpeg 2=h264][1 byte flags: bit0=keyframe][4 bytes width][4 bytes height][raw bytes]
```
Peers advertise `"bin"` in their HELLO `caps` to receive binary frames; otherwise the legacy JSON `FILE_CHUNK` / `STREAM_FRAME` with base64 `data` is sent.

### Capabilities
`HELLO` and `HELLO_ACK` may include `caps` (array of strings) and `platform`. Known caps: `bin` (binary frames), `h264` (MediaCodec/VideoToolbox H.264 stream frames), `tls`, `multi` (session pool, several paired devices at once).

### Multiple devices
Each app keeps one session per paired device. Clipboard pushes are relayed to every other authenticated device; file transfers, streams and input events are routed by device id or stream id.

### Remote input
`DESKTOP_INPUT_EVENT` fields: `eventType` (`mouse_move`, `mouse_down`, `mouse_up`, `click`, `double_click`, `scroll`, `key_press`, `key_down`, `key_up`, `text`), normalized `x`/`y`, `button` (0 left, 1 right, 2 middle), `modifiers` bitmask (1 shift, 2 control, 4 option/alt, 8 command), `dx`/`dy` scroll deltas in pixels, `key` (key name such as `return`, `tab`, `f5`, `a`) and `text` for unicode injection.

`DEVICE_NOTIFICATION_DISMISS { id }` removes a notification previously forwarded with `DEVICE_NOTIFICATION`.

## Message Structure

Messages (other than the binary part of `FILE_CHUNK`) are JSON-encoded strings. Each message must contain a `type` field identifying the message type.

### Message Types

#### 1. HELLO
Sent immediately after TLS connection is established by the initiator (sender).

```json
{
  "type": "HELLO",
  "version": 1,
  "deviceId": "sender_device_id_hex",
  "deviceName": "Sender's MacBook"
}
```

#### 2. HELLO_ACK
Response to HELLO. Indicates whether the receiver recognizes the sender's deviceId (paired).

```json
{
  "type": "HELLO_ACK",
  "version": 1,
  "deviceId": "receiver_device_id_hex",
  "deviceName": "Receiver's Android",
  "paired": true
}
```

#### 3. PAIR_REQUEST
Requests pairing if not already paired. Contains the public key for future TLS pinning.

```json
{
  "type": "PAIR_REQUEST",
  "publicKey": "base64_encoded_public_key"
}
```

#### 4. PAIR_RESPONSE
Response to PAIR_REQUEST. `accepted` is true if the user confirmed the pairing PIN/QR.

```json
{
  "type": "PAIR_RESPONSE",
  "accepted": true,
  "publicKey": "base64_encoded_public_key_of_responder"
}
```

#### 5. TRANSFER_REQUEST
Proposes a file transfer.

```json
{
  "type": "TRANSFER_REQUEST",
  "transferId": "uuid-string",
  "totalFiles": 2,
  "totalSize": 10485760
}
```

#### 6. TRANSFER_RESPONSE
Accepts or rejects the transfer.

```json
{
  "type": "TRANSFER_RESPONSE",
  "transferId": "uuid-string",
  "accepted": true
}
```

#### 7. FILE_META
Sends metadata for the next file to be transferred.

```json
{
  "type": "FILE_META",
  "transferId": "uuid-string",
  "fileId": "uuid-string",
  "name": "photo.jpg",
  "size": 5242880,
  "mimeType": "image/jpeg"
}
```

#### 8. FILE_CHUNK
Contains binary data for the file. The payload of `FILE_CHUNK` is structured differently:
`[JSON Length (2 bytes big-endian)] [JSON String] [Binary Chunk]`

JSON String:
```json
{
  "type": "FILE_CHUNK",
  "fileId": "uuid-string",
  "offset": 0
}
```
Legacy form. Peers that advertise `bin` receive the binary file-chunk frame described above (1 MB chunks). The receiver reports `PROGRESS` every 4 MB; the sender relies on TCP backpressure (a blocking write per chunk) rather than an application window.

#### 9. FILE_COMPLETE
Indicates all chunks for the file have been sent. Contains SHA-256 hash for integrity verification.

```json
{
  "type": "FILE_COMPLETE",
  "fileId": "uuid-string",
  "sha256": "hex_string_hash"
}
```

#### 10. FILE_ACK
Acknowledges receipt and successful verification of the file.

```json
{
  "type": "FILE_ACK",
  "fileId": "uuid-string",
  "verified": true
}
```

#### 11. PROGRESS
Sent periodically to update transfer progress.

```json
{
  "type": "PROGRESS",
  "transferId": "uuid-string",
  "fileId": "uuid-string",
  "bytesReceived": 1024000
}
```

#### 12. CANCEL
Cancels a transfer. Can be sent by either party.

```json
{
  "type": "CANCEL",
  "transferId": "uuid-string"
}
```

#### 13. ERROR
Indicates an error occurred.

```json
{
  "type": "ERROR",
  "code": 2004,
  "message": "Checksum mismatch"
}
```

#### 14. PING / PONG
Keep-alive messages.

```json
{
  "type": "PING"
}
```

```json
{
  "type": "PONG"
}
```

### Universal Clipboard Messages

#### 15. CLIPBOARD_PUSH
Pushes text clipboard content.

```json
{
  "type": "CLIPBOARD_PUSH",
  "sequenceNumber": 12345,
  "content": "copied text"
}
```

#### 16. CLIPBOARD_ACK
Acknowledges receipt of clipboard content to prevent loops.

```json
{
  "type": "CLIPBOARD_ACK",
  "sequenceNumber": 12345
}
```

## Error Codes
| Code | Meaning |
|------|---------|
| 1001 | Unsupported protocol version |
| 1002 | Authentication failed |
| 1003 | Device not paired |
| 2001 | Transfer rejected by user |
| 2002 | Insufficient storage |
| 2003 | File too large |
| 2004 | Checksum mismatch |
| 2005 | Transfer timeout |
| 2006 | Transfer cancelled |
| 3001 | Invalid message format |
| 3002 | Unexpected message type |
| 3003 | Connection lost |
