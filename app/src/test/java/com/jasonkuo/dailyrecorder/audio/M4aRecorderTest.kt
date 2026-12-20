package com.jasonkuo.dailyrecorder.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class M4aRecorderTest {

    @Test
    fun buildAdtsHeader_packsSyncWordRateChannelsAndLengthCorrectly() {
        val payloadSize = 250
        val header = M4aRecorder.buildAdtsHeader(sampleRate = 48_000, channels = 2, payloadSize = payloadSize)
        assertEquals(7, header.size)

        // 12-bit syncword 0xFFF + MPEG-4 + layer 0 + protection_absent 1
        assertEquals(0xFF, header[0].toInt() and 0xFF)
        assertEquals(0xF1, header[1].toInt() and 0xFF)

        // profile_ObjectType = 1 (AAC-LC), freqIdx = 3 (48kHz), chanCfg = 2
        val b2 = header[2].toInt() and 0xFF
        val b3 = header[3].toInt() and 0xFF
        val b4 = header[4].toInt() and 0xFF
        val b5 = header[5].toInt() and 0xFF
        val profile = (b2 ushr 6) and 0x03
        val freqIdx = (b2 ushr 2) and 0x0F
        val channels = ((b2 and 0x01) shl 2) or ((b3 ushr 6) and 0x03)
        val packetLen = ((b3 and 0x03) shl 11) or (b4 shl 3) or ((b5 ushr 5) and 0x07)

        assertEquals(1, profile)
        assertEquals(3, freqIdx)
        assertEquals(2, channels)
        assertEquals(payloadSize + 7, packetLen)
    }

    @Test
    fun buildAdtsHeader_supports16kHzMono() {
        val header = M4aRecorder.buildAdtsHeader(sampleRate = 16_000, channels = 1, payloadSize = 100)
        val b2 = header[2].toInt() and 0xFF
        val b3 = header[3].toInt() and 0xFF
        val freqIdx = (b2 ushr 2) and 0x0F
        val channels = ((b2 and 0x01) shl 2) or ((b3 ushr 6) and 0x03)

        assertEquals(8, freqIdx) // 16000 Hz
        assertEquals(1, channels)
    }
}
