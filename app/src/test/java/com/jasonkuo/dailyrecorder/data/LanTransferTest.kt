package com.jasonkuo.dailyrecorder.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream

class LanTransferTest {

    @Test
    fun beaconJson_roundTripsDeviceNameAndPort() {
        val raw = LanTransferManager.buildBeaconJson("Xiaomi Pad 6S Pro", 45872, "abcd1234")
        val peer = LanTransferManager.parseBeaconJson(raw, "192.168.1.88")
        assertNotNull(peer)
        assertEquals("Xiaomi Pad 6S Pro", peer!!.name)
        assertEquals("192.168.1.88", peer.host)
        assertEquals(45872, peer.port)
        assertEquals("abcd1234", peer.instanceId)
    }

    @Test
    fun beaconJson_rejectsOtherAppsOrInvalidPorts() {
        assertNull(LanTransferManager.parseBeaconJson("""{"app":"other","name":"X","port":45872}""", "192.168.1.2"))
        assertNull(LanTransferManager.parseBeaconJson("""{"app":"voxfolio","name":"X","port":0}""", "192.168.1.2"))
        assertNull(LanTransferManager.parseBeaconJson("not json", "192.168.1.2"))
    }

    @Test
    fun parseHostPort_handlesVariousFormats() {
        assertEquals("192.168.1.105" to 45872, LanTransferManager.parseHostPort("192.168.1.105:45872"))
        assertEquals("192.168.1.105" to 45872, LanTransferManager.parseHostPort("192.168.1.105"))
        assertEquals("192.168.1.105" to 9000, LanTransferManager.parseHostPort("http://192.168.1.105:9000/upload"))
        assertNull(LanTransferManager.parseHostPort(""))
        assertNull(LanTransferManager.parseHostPort("192.168.1.105:99999"))
    }

    @Test
    fun parseHttpRequest_preservesBinaryBodyAfterHeaders() {
        val headerBytes = (
            "POST /upload HTTP/1.1\r\n" +
                "Host: 192.168.1.10:45872\r\n" +
                "Content-Length: 4\r\n" +
                "X-Filename: test.m4a\r\n" +
                "\r\n"
            ).toByteArray(Charsets.US_ASCII)
        val bodyBytes = byteArrayOf(0x00, 0x11, 0x7F, 0xFF.toByte())
        val stream = ByteArrayInputStream(headerBytes + bodyBytes)

        val req = LanTransferManager.parseHttpRequest(stream)
        assertNotNull(req)
        assertEquals("POST", req!!.method)
        assertEquals("/upload", req.path)
        assertEquals("4", req.headers["content-length"])
        assertEquals("test.m4a", req.headers["x-filename"])

        val remaining = stream.readBytes()
        assertArrayEquals(bodyBytes, remaining)
    }
}
