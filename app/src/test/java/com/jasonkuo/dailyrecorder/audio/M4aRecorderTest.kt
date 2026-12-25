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

    @Test
    fun parseAdtsHeader_roundTripsBuildAdtsHeaderAndCsd0() {
        val hdr48 = M4aRecorder.buildAdtsHeader(sampleRate = 48_000, channels = 2, payloadSize = 312)
        val parsed48 = AacCodec.parseAdtsHeader(hdr48)!!
        assertEquals(2, parsed48.profile)
        assertEquals(3, parsed48.freqIdx)
        assertEquals(48_000, parsed48.sampleRate)
        assertEquals(2, parsed48.channels)
        assertEquals(7, parsed48.headerSize)
        assertEquals(312, parsed48.payloadLength)
        val csd48 = AacCodec.buildAacCsd0(parsed48.profile, parsed48.freqIdx, parsed48.channels)
        assertEquals(0x11, csd48[0].toInt() and 0xFF)
        assertEquals(0x90, csd48[1].toInt() and 0xFF)

        val hdr16 = M4aRecorder.buildAdtsHeader(sampleRate = 16_000, channels = 1, payloadSize = 95)
        val parsed16 = AacCodec.parseAdtsHeader(hdr16)!!
        assertEquals(16_000, parsed16.sampleRate)
        assertEquals(1, parsed16.channels)
        assertEquals(95, parsed16.payloadLength)
        val csd16 = AacCodec.buildAacCsd0(parsed16.profile, parsed16.freqIdx, parsed16.channels)
        assertEquals(0x14, csd16[0].toInt() and 0xFF)
        assertEquals(0x08, csd16[1].toInt() and 0xFF)
    }
}
