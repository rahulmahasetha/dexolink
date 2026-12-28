package com.macdroid.networking

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

class ProtocolCodec {
    companion object {
        const val MAX_MESSAGE_SIZE = 16 * 1024 * 1024
        const val BINARY_MARKER: Byte = 0x00
        const val FRAME_FILE_CHUNK: Byte = 1
        const val FRAME_STREAM: Byte = 2

        const val CODEC_JPEG: Byte = 1
        const val CODEC_H264: Byte = 2

        fun codecName(code: Byte): String = if (code == CODEC_H264) "h264" else "jpeg"
        fun codecCode(name: String): Byte = if (name.equals("h264", ignoreCase = true)) CODEC_H264 else CODEC_JPEG
    }

    fun encode(message: ProtocolMessage): ByteArray {
        val payload = when {
            message is FileChunkMessage && message.bytes != null -> encodeFileChunk(message)
            message is StreamFrameMessage && message.bytes != null -> encodeStreamFrame(message)
            else -> message.toJson().toString().toByteArray(StandardCharsets.UTF_8)
        }
        return encodePayload(payload)
    }

    fun encodePayload(payload: ByteArray): ByteArray {
        require(payload.size <= MAX_MESSAGE_SIZE) { "Message too large" }
        val buffer = ByteBuffer.allocate(4 + payload.size)
        buffer.putInt(payload.size)
        buffer.put(payload)
        return buffer.array()
    }

    fun decodePayload(buffer: ByteBuffer): Pair<ByteArray, Int>? {
        if (buffer.remaining() < 4) return null
        buffer.mark()
        val length = buffer.int
        if (length > MAX_MESSAGE_SIZE || length < 0) {
            throw IllegalArgumentException("Invalid message length: $length")
        }
        if (buffer.remaining() < length) {
            buffer.reset()
            return null
        }
        val payload = ByteArray(length)
        buffer.get(payload)
        return Pair(payload, 4 + length)
    }

    fun decodeMessage(payload: ByteArray): ProtocolMessage {
        if (payload.isNotEmpty() && payload[0] == BINARY_MARKER) {
            return decodeBinary(payload)
        }
        return ProtocolMessage.fromJson(String(payload, StandardCharsets.UTF_8))
    }

    /** Writes a binary file chunk straight to the stream, skipping the intermediate copies. */
    fun writeFileChunk(out: java.io.DataOutputStream, msg: FileChunkMessage) {
        val id = msg.fileId.toByteArray(StandardCharsets.UTF_8)
        val data = msg.bytes!!
        out.writeInt(2 + 2 + id.size + 8 + data.size)
        out.writeByte(BINARY_MARKER.toInt())
        out.writeByte(FRAME_FILE_CHUNK.toInt())
        out.writeShort(id.size)
        out.write(id)
        out.writeLong(msg.offset)
        out.write(data)
    }

    private fun encodeFileChunk(msg: FileChunkMessage): ByteArray {
        val id = msg.fileId.toByteArray(StandardCharsets.UTF_8)
        val data = msg.bytes!!
        val buf = ByteBuffer.allocate(2 + 2 + id.size + 8 + data.size)
        buf.put(BINARY_MARKER).put(FRAME_FILE_CHUNK)
        buf.putShort(id.size.toShort()).put(id)
        buf.putLong(msg.offset)
        buf.put(data)
        return buf.array()
    }

    private fun encodeStreamFrame(msg: StreamFrameMessage): ByteArray {
        val id = msg.streamId.toByteArray(StandardCharsets.UTF_8)
        val data = msg.bytes!!
        val buf = ByteBuffer.allocate(2 + 2 + id.size + 8 + 1 + 1 + 4 + 4 + data.size)
        buf.put(BINARY_MARKER).put(FRAME_STREAM)
        buf.putShort(id.size.toShort()).put(id)
        buf.putLong(msg.sequence)
        buf.put(codecCode(msg.format))
        buf.put(if (msg.keyframe) 1 else 0)
        buf.putInt(msg.width).putInt(msg.height)
        buf.put(data)
        return buf.array()
    }

    private fun decodeBinary(payload: ByteArray): ProtocolMessage {
        val buf = ByteBuffer.wrap(payload)
        buf.get()
        val frameType = buf.get()
        val idLen = buf.short.toInt() and 0xFFFF
        val idBytes = ByteArray(idLen)
        buf.get(idBytes)
        val id = String(idBytes, StandardCharsets.UTF_8)
        return when (frameType) {
            FRAME_FILE_CHUNK -> {
                val offset = buf.long
                val data = ByteArray(buf.remaining())
                buf.get(data)
                FileChunkMessage(fileId = id, offset = offset, bytes = data)
            }
            FRAME_STREAM -> {
                val seq = buf.long
                val codec = buf.get()
                val flags = buf.get()
                val w = buf.int
                val h = buf.int
                val data = ByteArray(buf.remaining())
                buf.get(data)
                StreamFrameMessage(
                    streamId = id,
                    sequence = seq,
                    format = codecName(codec),
                    width = w,
                    height = h,
                    keyframe = (flags.toInt() and 1) == 1,
                    bytes = data
                )
            }
            else -> throw IllegalArgumentException("Unknown binary frame type: $frameType")
        }
    }
}
