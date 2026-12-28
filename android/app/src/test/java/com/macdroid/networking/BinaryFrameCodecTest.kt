package com.macdroid.networking

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class BinaryFrameCodecTest {

    private val codec = ProtocolCodec()

    private fun roundTrip(message: ProtocolMessage): ProtocolMessage {
        val encoded = codec.encode(message)
        val payload = codec.decodePayload(ByteBuffer.wrap(encoded))!!
        assertEquals(encoded.size, payload.second)
        return codec.decodeMessage(payload.first)
    }

    @Test
    fun fileChunkTravelsAsRawBytes() {
        val data = ByteArray(1024 * 1024) { (it % 251).toByte() }
        val encoded = codec.encode(FileChunkMessage("file-1", 5L * 1024 * 1024, bytes = data))
        assertEquals(ProtocolCodec.BINARY_MARKER, encoded[4])
        assertEquals(ProtocolCodec.FRAME_FILE_CHUNK, encoded[5])
        assertTrue(encoded.size < data.size + 64)

        val decoded = roundTrip(FileChunkMessage("file-1", 5L * 1024 * 1024, bytes = data)) as FileChunkMessage
        assertEquals("file-1", decoded.fileId)
        assertEquals(5L * 1024 * 1024, decoded.offset)
        assertArrayEquals(data, decoded.payload())
    }

    @Test
    fun legacyBase64ChunkStillDecodes() {
        val data = byteArrayOf(1, 2, 3, 4, 5)
        val legacy = FileChunkMessage("f", 0L, java.util.Base64.getEncoder().encodeToString(data))
        val json = legacy.toJson().toString().toByteArray()
        val decoded = codec.decodeMessage(json) as FileChunkMessage
        assertEquals("f", decoded.fileId)
        assertEquals(0L, decoded.offset)
        assertEquals(java.util.Base64.getEncoder().encodeToString(data), decoded.data)
    }

    @Test
    fun streamFrameCarriesCodecAndKeyframe() {
        val nal = byteArrayOf(0, 0, 0, 1, 0x65, 9, 9, 9)
        val decoded = roundTrip(StreamFrameMessage("stream-x", 77, "h264", 1280, 720, keyframe = true, bytes = nal)) as StreamFrameMessage
        assertEquals("stream-x", decoded.streamId)
        assertEquals(77L, decoded.sequence)
        assertEquals("h264", decoded.format)
        assertEquals(1280, decoded.width)
        assertEquals(720, decoded.height)
        assertTrue(decoded.keyframe)
        assertArrayEquals(nal, decoded.payload())

        val jpeg = roundTrip(StreamFrameMessage("s", 1, "jpeg", 640, 480, keyframe = false, bytes = byteArrayOf(9))) as StreamFrameMessage
        assertEquals("jpeg", jpeg.format)
        assertFalse(jpeg.keyframe)
    }

    @Test
    fun helloAdvertisesCapabilities() {
        val decoded = roundTrip(HelloMessage(3, "abc", "Pixel", PeerCaps.local, "android")) as HelloMessage
        assertEquals(PeerCaps.local, decoded.caps)
        assertEquals("android", decoded.platform)
        val ack = roundTrip(HelloAckMessage(3, "m", "Mac", true, setOf(PeerCaps.BINARY), "mac")) as HelloAckMessage
        assertTrue(ack.paired)
        assertEquals(setOf(PeerCaps.BINARY), ack.caps)
    }

    @Test
    fun inputEventKeepsModifiersAndText() {
        val decoded = roundTrip(DesktopInputEventMessage("s", "key_press", 0.0, 0.0, 0, "c", 8, 0.0, 0.0, null)) as DesktopInputEventMessage
        assertEquals(8, decoded.modifiers)
        assertEquals("c", decoded.key)
        val typed = roundTrip(DesktopInputEventMessage("s", "text", 0.0, 0.0, 0, null, 0, 0.0, 0.0, "héllo")) as DesktopInputEventMessage
        assertEquals("héllo", typed.text)
        val scroll = roundTrip(DesktopInputEventMessage("s", "scroll", 0.5, 0.5, 0, null, 0, -12.5, 30.0)) as DesktopInputEventMessage
        assertEquals(-12.5, scroll.dx, 0.0001)
        assertEquals(30.0, scroll.dy, 0.0001)
    }
}
