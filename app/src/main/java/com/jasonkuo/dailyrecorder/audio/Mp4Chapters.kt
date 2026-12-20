package com.jasonkuo.dailyrecorder.audio

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class AudioChapter(
    val title: String,
    val startMs: Long,
    val durationMs: Long,
)

/**
 * 向 M4A (MP4) 文件写入章节信息，同时写入两种通用标准以兼容所有主流播放器：
 * 1. QuickTime 文本章节轨（`tref/chap` + `text` 轨道）：兼容 Apple 生态、Pocket Casts、AntennaPod、VLC 等；
 * 2. Nero 章节盒（`moov/udta/chpl`）：兼容 VLC、ExoPlayer/Media3、foobar2000、多数安卓有声书播放器。
 *
 * 采用“保留原音轨 mdat 偏移不变，追加章节 mdat 并重写 moov”的策略，安全且无须重编码。
 */
object Mp4Chapters {

    private data class BoxRef(
        val type: String,
        val offset: Long,
        val size: Long,
        val headerSize: Int,
    )

    fun readChapters(m4aFile: File): List<AudioChapter> {
        if (!m4aFile.exists() || m4aFile.length() < 16) return emptyList()
        return runCatching {
            val topBoxes = readTopLevelBoxes(m4aFile)
            val moovRef = topBoxes.firstOrNull { it.type == "moov" } ?: return emptyList()
            val moovSize = moovRef.size.toInt()
            if (moovSize <= moovRef.headerSize || moovSize > 16 * 1024 * 1024) return emptyList()
            val moovBytes = ByteArray(moovSize)
            RandomAccessFile(m4aFile, "r").use { raf ->
                raf.seek(moovRef.offset)
                raf.readFully(moovBytes)
            }
            val moovChildren = parseChildBoxes(moovBytes, moovRef.headerSize, moovBytes.size)
            val udtaBox = moovChildren.firstOrNull { it.type == "udta" } ?: return emptyList()
            val udtaStart = udtaBox.offset.toInt() + udtaBox.headerSize
            val udtaEnd = (udtaBox.offset + udtaBox.size).toInt().coerceAtMost(moovBytes.size)
            val udtaChildren = parseChildBoxes(moovBytes, udtaStart, udtaEnd)
            val chplBox = udtaChildren.firstOrNull { it.type == "chpl" } ?: return emptyList()
            parseChplBox(
                moovBytes,
                chplBox.offset.toInt() + chplBox.headerSize,
                (chplBox.offset + chplBox.size).toInt().coerceAtMost(moovBytes.size),
            )
        }.getOrDefault(emptyList())
    }

    private fun parseChplBox(bytes: ByteArray, start: Int, end: Int): List<AudioChapter> {
        if (end - start < 5) return emptyList()
        val version = bytes[start].toInt() and 0xff
        var pos = start + 4 // version(1) + flags(3)
        if (version >= 1) pos += 4 // reserved(4)
        if (pos >= end) return emptyList()
        val count = bytes[pos].toInt() and 0xff
        pos++
        val raw = ArrayList<Pair<Long, String>>(count)
        for (i in 0 until count) {
            if (pos + 9 > end) break
            val start100ns = readU64(bytes, pos)
            pos += 8
            val titleLen = bytes[pos].toInt() and 0xff
            pos++
            if (pos + titleLen > end) break
            val title = String(bytes, pos, titleLen, Charsets.UTF_8)
            pos += titleLen
            raw += (start100ns / 10_000L).coerceAtLeast(0L) to title
        }
        return raw.mapIndexed { idx, (startMs, title) ->
            val nextStart = raw.getOrNull(idx + 1)?.first ?: startMs
            AudioChapter(
                title = title,
                startMs = startMs,
                durationMs = (nextStart - startMs).coerceAtLeast(0L),
            )
        }
    }

    fun writeChapters(m4aFile: File, chapters: List<AudioChapter>) {
        if (chapters.isEmpty() || !m4aFile.exists()) return

        val topBoxes = readTopLevelBoxes(m4aFile)
        val moovRef = topBoxes.firstOrNull { it.type == "moov" }
            ?: throw IOException("M4A file is missing the moov box")

        val moovBytes = ByteArray(moovRef.size.toInt())
        RandomAccessFile(m4aFile, "r").use { raf ->
            raf.seek(moovRef.offset)
            raf.readFully(moovBytes)
        }

        val moovChildren = parseChildBoxes(moovBytes, moovRef.headerSize, moovBytes.size)
        val mvhdBox = moovChildren.firstOrNull { it.type == "mvhd" }
            ?: throw IOException("M4A file is missing the mvhd box")
        val audioTrakBox = moovChildren.firstOrNull { it.type == "trak" }
            ?: throw IOException("M4A file is missing the audio trak box")

        val mvhdInfo = parseMvhd(moovBytes, mvhdBox)
        val chapterTrackId = maxOf(mvhdInfo.nextTrackId, 2)
        val updatedMvhd = patchMvhdNextTrackId(
            moovBytes.copyOfRange(mvhdBox.offset.toInt(), (mvhdBox.offset + mvhdBox.size).toInt()),
            mvhdBox.headerSize,
            chapterTrackId + 1,
        )

        val updatedAudioTrak = injectTrefChap(
            moovBytes.copyOfRange(audioTrakBox.offset.toInt(), (audioTrakBox.offset + audioTrakBox.size).toInt()),
            audioTrakBox.headerSize,
            chapterTrackId,
        )

        // 决定新章节 mdat 的写入位置：
        // 若 moov 在文件末尾，则直接从 moovOffset 覆盖写入新 mdat + 新 moov；
        // 若 moov 在 mdat 之前，则把旧 moov 标记为 free，在文件末尾追加新 mdat + 新 moov。
        val fileLen = m4aFile.length()
        val moovAtEnd = (moovRef.offset + moovRef.size == fileLen)
        val newMdatOffset = if (moovAtEnd) moovRef.offset else fileLen

        // 构造章节文本样本数据（每个样本 = 2 字节大端长度 + UTF-8 文本 + encd UTF-8 标记）
        val samplePayloads = chapters.map { buildTextSample(it.title) }
        val mdatPayloadStart = newMdatOffset + 8L
        val sampleOffsets = LongArray(samplePayloads.size)
        var cursor = mdatPayloadStart
        val mdatBody = ByteArrayOutputStream()
        samplePayloads.forEachIndexed { i, sample ->
            sampleOffsets[i] = cursor
            mdatBody.write(sample)
            cursor += sample.size
        }
        val chapterMdat = wrapBox("mdat", mdatBody.toByteArray())

        val totalDurationMs = chapters.sumOf { it.durationMs.coerceAtLeast(1L) }
        val chapterTrak = buildChapterTrak(
            trackId = chapterTrackId,
            mvhdTimescale = mvhdInfo.timescale,
            mvhdDuration = mvhdInfo.duration,
            chapters = chapters,
            sampleSizes = samplePayloads.map { it.size },
            sampleOffsets = sampleOffsets,
            totalDurationMs = totalDurationMs,
        )

        val chplBox = buildChplBox(chapters)
        val existingUdta = moovChildren.firstOrNull { it.type == "udta" }
        val updatedUdta = if (existingUdta != null) {
            val udtaBytes = moovBytes.copyOfRange(existingUdta.offset.toInt(), (existingUdta.offset + existingUdta.size).toInt())
            val udtaChildren = parseChildBoxes(udtaBytes, existingUdta.headerSize, udtaBytes.size)
            val body = ByteArrayOutputStream()
            udtaChildren.filter { it.type != "chpl" }.forEach { c ->
                body.write(udtaBytes, c.offset.toInt(), c.size.toInt())
            }
            body.write(chplBox)
            wrapBox("udta", body.toByteArray())
        } else {
            wrapBox("udta", chplBox)
        }

        val newMoovBody = ByteArrayOutputStream()
        var audioTrakReplaced = false
        for (child in moovChildren) {
            when {
                child.type == "mvhd" -> newMoovBody.write(updatedMvhd)
                child.type == "trak" && !audioTrakReplaced -> {
                    newMoovBody.write(updatedAudioTrak)
                    audioTrakReplaced = true
                }
                child.type == "udta" -> { /* 稍后统一写入 updatedUdta */ }
                else -> newMoovBody.write(moovBytes, child.offset.toInt(), child.size.toInt())
            }
        }
        newMoovBody.write(chapterTrak)
        newMoovBody.write(updatedUdta)
        val newMoov = wrapBox("moov", newMoovBody.toByteArray())

        RandomAccessFile(m4aFile, "rw").use { raf ->
            if (!moovAtEnd) {
                // 把旧 moov 改成 free，保持原 mdat 中所有音频采样偏移完全有效
                raf.seek(moovRef.offset + 4)
                raf.write("free".toByteArray(Charsets.US_ASCII))
            }
            raf.seek(newMdatOffset)
            raf.write(chapterMdat)
            raf.write(newMoov)
            raf.setLength(newMdatOffset + chapterMdat.size + newMoov.size)
        }
    }

    // ---------------- Box 解析与修改 ----------------

    private fun readTopLevelBoxes(file: File): List<BoxRef> {
        val list = mutableListOf<BoxRef>()
        RandomAccessFile(file, "r").use { raf ->
            val len = raf.length()
            var pos = 0L
            val hdr = ByteArray(8)
            while (pos + 8 <= len) {
                raf.seek(pos)
                raf.readFully(hdr)
                val bb = ByteBuffer.wrap(hdr).order(ByteOrder.BIG_ENDIAN)
                val size32 = bb.int.toLong() and 0xffffffffL
                val type = String(hdr, 4, 4, Charsets.US_ASCII)
                val (boxSize, hdrSize) = when (size32) {
                    0L -> (len - pos) to 8
                    1L -> {
                        if (pos + 16 > len) break
                        raf.readLong() to 16
                    }
                    else -> size32 to 8
                }
                if (boxSize < hdrSize || pos + boxSize > len) break
                list += BoxRef(type, pos, boxSize, hdrSize)
                pos += boxSize
            }
        }
        return list
    }

    private fun parseChildBoxes(data: ByteArray, start: Int, end: Int): List<BoxRef> {
        val list = mutableListOf<BoxRef>()
        var pos = start
        while (pos + 8 <= end) {
            val size32 = readU32(data, pos)
            val type = String(data, pos + 4, 4, Charsets.US_ASCII)
            val (boxSize, hdrSize) = when (size32) {
                0L -> (end - pos).toLong() to 8
                1L -> {
                    if (pos + 16 > end) break
                    readU64(data, pos + 8) to 16
                }
                else -> size32 to 8
            }
            if (boxSize < hdrSize || pos + boxSize > end) break
            list += BoxRef(type, pos.toLong(), boxSize, hdrSize)
            pos += boxSize.toInt()
        }
        return list
    }

    private data class MvhdInfo(val timescale: Int, val duration: Long, val nextTrackId: Int)

    private fun parseMvhd(moov: ByteArray, box: BoxRef): MvhdInfo {
        val p = box.offset.toInt() + box.headerSize
        val version = moov[p].toInt() and 0xff
        return if (version == 1) {
            val timescale = readU32(moov, p + 20).toInt()
            val duration = readU64(moov, p + 24)
            val nextTrackId = readU32(moov, p + 108).toInt()
            MvhdInfo(timescale, duration, nextTrackId)
        } else {
            val timescale = readU32(moov, p + 12).toInt()
            val duration = readU32(moov, p + 16)
            val nextTrackId = readU32(moov, p + 96).toInt()
            MvhdInfo(timescale, duration, nextTrackId)
        }
    }

    private fun patchMvhdNextTrackId(mvhd: ByteArray, headerSize: Int, nextTrackId: Int): ByteArray {
        val version = mvhd[headerSize].toInt() and 0xff
        val pos = headerSize + if (version == 1) 108 else 96
        if (pos + 4 <= mvhd.size) {
            writeU32(mvhd, pos, nextTrackId.toLong())
        }
        return mvhd
    }

    private fun injectTrefChap(trak: ByteArray, headerSize: Int, chapterTrackId: Int): ByteArray {
        val children = parseChildBoxes(trak, headerSize, trak.size)
        val chapBox = wrapBox("chap", u32Bytes(chapterTrackId.toLong()))
        val body = ByteArrayOutputStream()
        var wroteTref = false
        for (c in children) {
            if (c.type == "tref") {
                val trefChildren = parseChildBoxes(trak, c.offset.toInt() + c.headerSize, (c.offset + c.size).toInt())
                val trefBody = ByteArrayOutputStream()
                trefChildren.filter { it.type != "chap" }.forEach { tc ->
                    trefBody.write(trak, tc.offset.toInt(), tc.size.toInt())
                }
                trefBody.write(chapBox)
                body.write(wrapBox("tref", trefBody.toByteArray()))
                wroteTref = true
            } else {
                body.write(trak, c.offset.toInt(), c.size.toInt())
            }
        }
        if (!wroteTref) {
            body.write(wrapBox("tref", chapBox))
        }
        return wrapBox("trak", body.toByteArray())
    }

    // ---------------- 章节轨与 Nero chpl 构造 ----------------

    private fun buildTextSample(title: String): ByteArray {
        val utf8 = title.toByteArray(Charsets.UTF_8)
        val len = utf8.size.coerceAtMost(65535)
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { d ->
            d.writeShort(len)
            d.write(utf8, 0, len)
            // QuickTime UTF-8 编码修饰盒 (encd)
            d.writeInt(12)
            d.writeBytes("encd")
            d.writeInt(0x00000100)
        }
        return out.toByteArray()
    }

    private fun buildChapterTrak(
        trackId: Int,
        mvhdTimescale: Int,
        mvhdDuration: Long,
        chapters: List<AudioChapter>,
        sampleSizes: List<Int>,
        sampleOffsets: LongArray,
        totalDurationMs: Long,
    ): ByteArray {
        val tkhdDuration = if (mvhdDuration > 0) mvhdDuration else totalDurationMs * mvhdTimescale / 1000L

        // tkhd (version 0, flags = 0 表示不作为可见画面渲染，仅作章节元数据)
        val tkhd = wrapFullBox("tkhd", 0, 0) { d ->
            d.writeInt(0) // creation_time
            d.writeInt(0) // modification_time
            d.writeInt(trackId)
            d.writeInt(0) // reserved
            d.writeInt(tkhdDuration.toInt())
            d.writeLong(0) // reserved[2]
            d.writeShort(0) // layer
            d.writeShort(0) // alternate_group
            d.writeShort(0) // volume
            d.writeShort(0) // reserved
            // identity matrix (9 ints)
            d.writeInt(0x00010000); d.writeInt(0); d.writeInt(0)
            d.writeInt(0); d.writeInt(0x00010000); d.writeInt(0)
            d.writeInt(0); d.writeInt(0); d.writeInt(0x40000000)
            d.writeInt(0) // width
            d.writeInt(0) // height
        }

        // mdhd (timescale = 1000 ms)
        val mdhd = wrapFullBox("mdhd", 0, 0) { d ->
            d.writeInt(0)
            d.writeInt(0)
            d.writeInt(1000)
            d.writeInt(totalDurationMs.toInt())
            d.writeShort(0x55C4) // language = und
            d.writeShort(0)
        }

        // hdlr (handler_type = text)
        val hdlr = wrapFullBox("hdlr", 0, 0) { d ->
            d.writeInt(0)
            d.writeBytes("text")
            d.writeInt(0); d.writeInt(0); d.writeInt(0)
            d.writeBytes("ChapterHandler")
            d.writeByte(0)
        }

        // gmhd -> gmin + text
        val gmin = wrapFullBox("gmin", 0, 0) { d ->
            d.writeShort(0x0040) // graphicsMode
            d.writeShort(0x8000); d.writeShort(0x8000); d.writeShort(0x8000) // opColor
            d.writeShort(0) // balance
            d.writeShort(0) // reserved
        }
        val gmhdText = wrapBox("text", ByteArray(36).apply {
            writeU32(this, 0, 0x00010000)
            writeU32(this, 16, 0x00010000)
            writeU32(this, 32, 0x40000000)
        })
        val gmhd = wrapBox("gmhd", concatBytes(gmin, gmhdText))

        // dinf -> dref -> url (self-contained)
        val urlBox = wrapFullBox("url ", 0, 1) {}
        val dref = wrapFullBox("dref", 0, 0) { d ->
            d.writeInt(1)
            d.write(urlBox)
        }
        val dinf = wrapBox("dinf", dref)

        // stsd -> text sample entry
        val textEntry = wrapBox("text", ByteArrayOutputStream().apply {
            DataOutputStream(this).use { d ->
                d.write(ByteArray(6)) // reserved
                d.writeShort(1) // data_reference_index
                d.writeInt(1) // displayFlags
                d.writeInt(1) // textJustification
                d.writeShort(0); d.writeShort(0); d.writeShort(0) // bgColor
                d.writeLong(0) // defaultTextBox
                d.writeLong(0) // reserved
                d.writeShort(0) // fontNumber
                d.writeShort(0) // fontFace
                d.writeByte(0) // reserved
                d.writeShort(0) // reserved
                d.writeShort(0); d.writeShort(0); d.writeShort(0) // fgColor
                d.writeByte(0) // fontName (empty pascal string)
            }
        }.toByteArray())
        val stsd = wrapFullBox("stsd", 0, 0) { d ->
            d.writeInt(1)
            d.write(textEntry)
        }

        // stts: 每个章节一个样本，时长为其毫秒时长
        val stts = wrapFullBox("stts", 0, 0) { d ->
            d.writeInt(chapters.size)
            for (ch in chapters) {
                d.writeInt(1)
                d.writeInt(ch.durationMs.coerceAtLeast(1L).toInt())
            }
        }

        // stsc: 每个 chunk 含 1 个样本
        val stsc = wrapFullBox("stsc", 0, 0) { d ->
            d.writeInt(1)
            d.writeInt(1) // first_chunk
            d.writeInt(1) // samples_per_chunk
            d.writeInt(1) // sample_description_index
        }

        // stsz
        val stsz = wrapFullBox("stsz", 0, 0) { d ->
            d.writeInt(0) // variable sample sizes
            d.writeInt(sampleSizes.size)
            for (s in sampleSizes) d.writeInt(s)
        }

        // stco / co64
        val needCo64 = sampleOffsets.any { it > 0xffffffffL }
        val stco = if (needCo64) {
            wrapFullBox("co64", 0, 0) { d ->
                d.writeInt(sampleOffsets.size)
                for (o in sampleOffsets) d.writeLong(o)
            }
        } else {
            wrapFullBox("stco", 0, 0) { d ->
                d.writeInt(sampleOffsets.size)
                for (o in sampleOffsets) d.writeInt(o.toInt())
            }
        }

        val stbl = wrapBox("stbl", concatBytes(stsd, stts, stsc, stsz, stco))
        val minf = wrapBox("minf", concatBytes(gmhd, dinf, stbl))
        val mdia = wrapBox("mdia", concatBytes(mdhd, hdlr, minf))
        return wrapBox("trak", concatBytes(tkhd, mdia))
    }

    private fun buildChplBox(chapters: List<AudioChapter>): ByteArray {
        val limited = chapters.take(255)
        return wrapFullBox("chpl", 1, 0) { d ->
            d.writeInt(0) // reserved
            d.writeByte(limited.size)
            for (ch in limited) {
                d.writeLong(ch.startMs * 10_000L) // 100ns 单位
                val utf8 = ch.title.toByteArray(Charsets.UTF_8)
                val len = utf8.size.coerceAtMost(255)
                d.writeByte(len)
                d.write(utf8, 0, len)
            }
        }
    }

    // ---------------- 字节工具 ----------------

    private fun wrapBox(type: String, body: ByteArray): ByteArray {
        val out = ByteArray(8 + body.size)
        writeU32(out, 0, out.size.toLong())
        System.arraycopy(type.toByteArray(Charsets.US_ASCII), 0, out, 4, 4)
        System.arraycopy(body, 0, out, 8, body.size)
        return out
    }

    private fun wrapFullBox(type: String, version: Int, flags: Int, writer: (DataOutputStream) -> Unit): ByteArray {
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { d ->
            d.writeInt((version shl 24) or (flags and 0x00ffffff))
            writer(d)
        }
        return wrapBox(type, baos.toByteArray())
    }

    private fun concatBytes(vararg arrays: ByteArray): ByteArray {
        val total = arrays.sumOf { it.size }
        val out = ByteArray(total)
        var pos = 0
        for (a in arrays) {
            System.arraycopy(a, 0, out, pos, a.size)
            pos += a.size
        }
        return out
    }

    private fun u32Bytes(v: Long): ByteArray = ByteArray(4).also { writeU32(it, 0, v) }

    private fun readU32(b: ByteArray, off: Int): Long =
        ByteBuffer.wrap(b, off, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xffffffffL

    private fun readU64(b: ByteArray, off: Int): Long =
        ByteBuffer.wrap(b, off, 8).order(ByteOrder.BIG_ENDIAN).long

    private fun writeU32(b: ByteArray, off: Int, v: Long) {
        b[off] = ((v ushr 24) and 0xff).toByte()
        b[off + 1] = ((v ushr 16) and 0xff).toByte()
        b[off + 2] = ((v ushr 8) and 0xff).toByte()
        b[off + 3] = (v and 0xff).toByte()
    }
}
