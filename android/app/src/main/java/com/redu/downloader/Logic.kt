package com.redu.downloader

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

/**
 * Android-এর উপর নির্ভর করে না এমন মূল লজিক — কম্পিউটারে সরাসরি পরীক্ষা করা যায়।
 * v1.3: সমান্তরাল chunk ডাউনলোড, বিরতি/আবার শুরু, সাবটাইটেল→SRT,
 * GIF বানানো, রিংটোন fade, সময় লেখা বোঝা, থাম্বনেইল লিংক।
 */

class HttpError(val code: Int) : Exception("HTTP $code")

// ---------- সংখ্যা ও সময় ----------

/** বাংলা সংখ্যা → ইংরেজি সংখ্যা (০১২৩ → 0123)। */
fun bnDigitsToEn(s: String): String = s.map { c ->
    val i = "০১২৩৪৫৬৭৮৯".indexOf(c)
    if (i >= 0) '0' + i else c
}.joinToString("")

/**
 * সময় লেখা বোঝা: "90" (সেকেন্ড), "1:30" (মিনিট:সেকেন্ড), "1:02:03"।
 * বাংলা সংখ্যাও চলবে। ভুল হলে null।
 */
fun parseTimeSec(raw: String): Long? {
    val s = bnDigitsToEn(raw.trim())
    if (s.isEmpty()) return null
    val parts = s.split(":")
    if (parts.size > 3) return null
    val nums = parts.map { it.trim().toLongOrNull() ?: return null }
    if (nums.any { it < 0 }) return null
    if (nums.size > 1 && nums.drop(1).any { it >= 60 }) return null
    return when (nums.size) {
        1 -> nums[0]
        2 -> nums[0] * 60 + nums[1]
        else -> nums[0] * 3600 + nums[1] * 60 + nums[2]
    }
}

fun normalizeQuery(q: String): String =
    q.trim().lowercase().replace(Regex("""\s+"""), " ")

// ---------- YouTube লিংক চেনা ----------

fun youtubeId(url: String): String? {
    val patterns = listOf(
        Regex("""[?&]v=([A-Za-z0-9_-]{6,})"""),
        Regex("""youtu\.be/([A-Za-z0-9_-]{6,})"""),
        Regex("""youtube\.com/(?:shorts|embed|live|v)/([A-Za-z0-9_-]{6,})""")
    )
    for (p in patterns) p.find(url)?.groupValues?.get(1)?.let { return it }
    return null
}

fun playlistId(url: String): String? =
    Regex("""[?&]list=([A-Za-z0-9_-]+)""").find(url)?.groupValues?.get(1)

/** শুধু প্লেলিস্টের লিংক (আলাদা ভিডিও নেই) কিনা। */
fun isPlaylistOnlyUrl(url: String): Boolean {
    if (playlistId(url) == null) return false
    return youtubeId(url) == null || url.contains("/playlist")
}

/**
 * থাম্বনেইলের সবচেয়ে বড় মানের লিংক আগে, তারপর ছোটগুলো।
 * maxresdefault না থাকলে YouTube ছোট placeholder দেয় — অ্যাপ মাপ দেখে পরেরটা নেয়।
 */
fun thumbnailCandidates(url: String, fallback: String): List<String> {
    val id = youtubeId(url)
    val list = mutableListOf<String>()
    if (id != null) {
        for (name in listOf("maxresdefault", "sddefault", "hqdefault", "mqdefault")) {
            list.add("https://i.ytimg.com/vi/$id/$name.jpg")
        }
    }
    if (fallback.isNotBlank() && fallback !in list) list.add(fallback)
    return list
}

// ---------- সাবটাইটেল → SRT ----------

data class SubChoice(val langTag: String, val auto: Boolean, val format: String)

/** বাংলা আগে (আসল, তারপর অটো), তারপর ইংরেজি, তারপর যেকোনো আসল। */
fun pickSubtitleIndex(subs: List<SubChoice>): Int {
    if (subs.isEmpty()) return -1
    fun lang(s: SubChoice) = s.langTag.lowercase().substringBefore("-").substringBefore("_")
    val order = listOf(
        subs.indexOfFirst { lang(it) == "bn" && !it.auto },
        subs.indexOfFirst { lang(it) == "bn" },
        subs.indexOfFirst { lang(it) == "en" && !it.auto },
        subs.indexOfFirst { lang(it) == "en" },
        subs.indexOfFirst { !it.auto },
        0
    )
    return order.first { it >= 0 }
}

fun formatSrtTime(ms: Long): String {
    val h = ms / 3600000; val m = (ms % 3600000) / 60000
    val s = (ms % 60000) / 1000; val milli = ms % 1000
    return String.format("%02d:%02d:%02d,%03d", h, m, s, milli)
}

private fun parseClockMs(t: String): Long? {
    val clean = t.trim().replace(',', '.')
    val parts = clean.split(":")
    return try {
        when (parts.size) {
            3 -> ((parts[0].toLong() * 60 + parts[1].toLong()) * 60) * 1000 +
                (parts[2].toDouble() * 1000).toLong()
            2 -> parts[0].toLong() * 60000 + (parts[1].toDouble() * 1000).toLong()
            else -> (clean.toDouble() * 1000).toLong()
        }
    } catch (e: Exception) { null }
}

private fun cleanSubText(s: String): String = s
    .replace(Regex("""<[^>]+>"""), "")
    .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
    .replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ")
    .replace(Regex("""[ \t]+"""), " ").trim()

private fun buildSrt(cues: List<Triple<Long, Long, String>>): String {
    val good = cues.filter { it.third.isNotBlank() && it.second > it.first }
        .sortedBy { it.first }
    val sb = StringBuilder()
    good.forEachIndexed { i, (start, end, text) ->
        sb.append(i + 1).append('\n')
        sb.append(formatSrtTime(start)).append(" --> ").append(formatSrtTime(end)).append('\n')
        sb.append(text).append("\n\n")
    }
    return sb.toString()
}

fun vttToSrt(content: String): String {
    val cues = mutableListOf<Triple<Long, Long, String>>()
    val blocks = content.replace("\r\n", "\n").split(Regex("""\n\s*\n"""))
    for (block in blocks) {
        val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val timeIdx = lines.indexOfFirst { it.contains("-->") }
        if (timeIdx < 0) continue
        val times = lines[timeIdx].split("-->")
        if (times.size != 2) continue
        val start = parseClockMs(times[0]) ?: continue
        val end = parseClockMs(times[1].trim().split(" ")[0]) ?: continue
        val text = lines.drop(timeIdx + 1).joinToString("\n") { cleanSubText(it) }
        cues.add(Triple(start, end, text))
    }
    return buildSrt(cues)
}

/** TTML/XML সাবটাইটেল (<p begin=".." end="..">) → SRT। */
fun ttmlToSrt(content: String): String {
    val cues = mutableListOf<Triple<Long, Long, String>>()
    val pRegex = Regex("""<p\b([^>]*)>(.*?)</p>""", RegexOption.DOT_MATCHES_ALL)
    for (m in pRegex.findAll(content)) {
        val attrs = m.groupValues[1]
        fun attr(name: String): String? =
            Regex("""$name\s*=\s*"([^"]+)"""").find(attrs)?.groupValues?.get(1)
        val begin = attr("begin") ?: continue
        val start = parseClockMs(begin) ?: continue
        val end = attr("end")?.let { parseClockMs(it) }
            ?: attr("dur")?.let { d -> parseClockMs(d)?.plus(start) }
            ?: continue
        val text = m.groupValues[2]
            .replace(Regex("""<br\s*/?>"""), "\n")
            .lines().joinToString("\n") { cleanSubText(it) }
            .replace(Regex("""\n+"""), "\n").trim()
        cues.add(Triple(start, end, text))
    }
    return buildSrt(cues)
}

/** YouTube transcript XML (<text start="1.2" dur="3.4">) → SRT। */
fun srvToSrt(content: String): String {
    val cues = mutableListOf<Triple<Long, Long, String>>()
    val re = Regex("""<text\b([^>]*)>(.*?)</text>""", RegexOption.DOT_MATCHES_ALL)
    for (m in re.findAll(content)) {
        val attrs = m.groupValues[1]
        fun attr(name: String): Double? =
            Regex("""$name\s*=\s*"([^"]+)"""").find(attrs)?.groupValues?.get(1)?.toDoubleOrNull()
        val start = attr("start") ?: continue
        val dur = attr("dur") ?: 2.0
        val text = cleanSubText(m.groupValues[2].replace("\n", " "))
        cues.add(Triple((start * 1000).toLong(), ((start + dur) * 1000).toLong(), text))
    }
    return buildSrt(cues)
}

/** যেকোনো সাবটাইটেল লেখা → SRT (format না জানলেও লেখা দেখে চেনে)। */
fun subtitleToSrt(content: String, formatSuffix: String): String {
    val fmt = formatSuffix.lowercase()
    val head = content.take(500)
    return when {
        fmt == "srt" || Regex("""\d{2}:\d{2}:\d{2},\d{3}\s*-->""").containsMatchIn(head) ->
            content.trim() + "\n"
        fmt == "vtt" || head.contains("WEBVTT") -> vttToSrt(content)
        content.contains("<text ") || content.contains("<text>") -> srvToSrt(content)
        else -> ttmlToSrt(content)
    }
}

// ---------- রিংটোন fade ও WAV ----------

/** PCM 16-bit নমুনায় শুরুতে ধীরে বাড়া, শেষে ধীরে কমা (fade)। */
fun applyFade(samples: ShortArray, sampleRate: Int, channels: Int,
              fadeInSec: Double, fadeOutSec: Double) {
    if (samples.isEmpty() || sampleRate <= 0 || channels <= 0) return
    val frames = samples.size / channels
    val inFrames = min(frames, (fadeInSec * sampleRate).toInt())
    val outFrames = min(frames, (fadeOutSec * sampleRate).toInt())
    for (f in 0 until inFrames) {
        val g = if (inFrames <= 1) 1.0 else f.toDouble() / inFrames
        for (c in 0 until channels) {
            val i = f * channels + c
            samples[i] = (samples[i] * g).toInt().toShort()
        }
    }
    for (f in 0 until outFrames) {
        val frame = frames - outFrames + f
        val g = if (outFrames <= 1) 0.0 else 1.0 - f.toDouble() / outFrames
        for (c in 0 until channels) {
            val i = frame * channels + c
            samples[i] = (samples[i] * g).toInt().toShort()
        }
    }
}

fun wavHeader(dataLen: Int, sampleRate: Int, channels: Int, bitsPerSample: Int = 16): ByteArray {
    val byteRate = sampleRate * channels * bitsPerSample / 8
    val blockAlign = channels * bitsPerSample / 8
    val out = ByteArray(44)
    fun putStr(off: Int, s: String) { s.forEachIndexed { i, c -> out[off + i] = c.code.toByte() } }
    fun putInt(off: Int, v: Int) {
        out[off] = (v and 0xFF).toByte(); out[off + 1] = ((v shr 8) and 0xFF).toByte()
        out[off + 2] = ((v shr 16) and 0xFF).toByte(); out[off + 3] = ((v shr 24) and 0xFF).toByte()
    }
    fun putShort(off: Int, v: Int) {
        out[off] = (v and 0xFF).toByte(); out[off + 1] = ((v shr 8) and 0xFF).toByte()
    }
    putStr(0, "RIFF"); putInt(4, 36 + dataLen); putStr(8, "WAVE")
    putStr(12, "fmt "); putInt(16, 16); putShort(20, 1); putShort(22, channels)
    putInt(24, sampleRate); putInt(28, byteRate); putShort(32, blockAlign)
    putShort(34, bitsPerSample); putStr(36, "data"); putInt(40, dataLen)
    return out
}

// ---------- GIF বানানো (নিজের encoder, কোনো library লাগে না) ----------

/** ছবির রং ২৫৬-তে কমানো (median cut) — GIF-এর জন্য। */
class GifQuantizer(private val pixels: IntArray) {
    val palette: IntArray
    val indices: ByteArray

    init {
        // রঙের হিসাব
        val counts = HashMap<Int, Int>()
        for (p in pixels) {
            val rgb = p and 0xFFFFFF
            counts[rgb] = (counts[rgb] ?: 0) + 1
        }
        val colors = counts.keys.toIntArray()
        val boxes = mutableListOf(colors)
        while (boxes.size < 256) {
            // সবচেয়ে বড় পরিসরের বাক্স ভাগ করো
            var bestIdx = -1; var bestRange = 0; var bestChannel = 0
            for ((bi, box) in boxes.withIndex()) {
                if (box.size < 2) continue
                for (ch in 0..2) {
                    val shift = 16 - ch * 8
                    var mn = 255; var mx = 0
                    for (c in box) {
                        val v = (c shr shift) and 0xFF
                        if (v < mn) mn = v; if (v > mx) mx = v
                    }
                    if (mx - mn > bestRange) { bestRange = mx - mn; bestIdx = bi; bestChannel = ch }
                }
            }
            if (bestIdx < 0 || bestRange == 0) break
            val box = boxes.removeAt(bestIdx)
            val shift = 16 - bestChannel * 8
            val sorted = box.sortedBy { (it shr shift) and 0xFF }.toIntArray()
            val mid = sorted.size / 2
            boxes.add(sorted.copyOfRange(0, mid))
            boxes.add(sorted.copyOfRange(mid, sorted.size))
        }
        palette = IntArray(boxes.size)
        val colorToIndex = HashMap<Int, Int>()
        for ((i, box) in boxes.withIndex()) {
            var r = 0L; var g = 0L; var b = 0L; var n = 0L
            for (c in box) {
                val w = (counts[c] ?: 1).toLong()
                r += ((c shr 16) and 0xFF) * w; g += ((c shr 8) and 0xFF) * w
                b += (c and 0xFF) * w; n += w
                colorToIndex[c] = i
            }
            palette[i] = if (n > 0)
                ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
            else 0
        }
        indices = ByteArray(pixels.size)
        for ((i, p) in pixels.withIndex()) {
            indices[i] = (colorToIndex[p and 0xFFFFFF] ?: 0).toByte()
        }
    }
}

/** GIF89a লেখা: একটার পর একটা ছবি (frame) দাও, শেষে finish()। */
class GifWriter(private val out: OutputStream, private val width: Int,
                private val height: Int, private val delayCs: Int) {
    private var started = false

    private fun writeHeader() {
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        writeShort(width); writeShort(height)
        out.write(0x70) // global color table নেই, 8-bit রং
        out.write(0); out.write(0)
        // বারবার চলার নির্দেশ (NETSCAPE2.0)
        out.write(0x21); out.write(0xFF); out.write(11)
        out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        out.write(3); out.write(1); writeShort(0); out.write(0)
        started = true
    }

    private fun writeShort(v: Int) { out.write(v and 0xFF); out.write((v shr 8) and 0xFF) }

    fun addFrame(argbPixels: IntArray) {
        require(argbPixels.size == width * height) { "frame size mismatch" }
        if (!started) writeHeader()
        val q = GifQuantizer(argbPixels)
        var tableSize = 2
        while (tableSize < q.palette.size) tableSize = tableSize shl 1
        var bits = 1
        while ((1 shl bits) < tableSize) bits++
        // Graphic Control Extension (দেরি)
        out.write(0x21); out.write(0xF9); out.write(4); out.write(0)
        writeShort(delayCs); out.write(0); out.write(0)
        // Image Descriptor + local color table
        out.write(0x2C); writeShort(0); writeShort(0); writeShort(width); writeShort(height)
        out.write(0x80 or (bits - 1))
        for (i in 0 until tableSize) {
            val c = if (i < q.palette.size) q.palette[i] else 0
            out.write((c shr 16) and 0xFF); out.write((c shr 8) and 0xFF); out.write(c and 0xFF)
        }
        val minCodeSize = max(2, bits)
        out.write(minCodeSize)
        writeLzw(q.indices, minCodeSize)
        out.write(0) // block শেষ
    }

    fun finish() {
        if (!started) writeHeader()
        out.write(0x3B)
        out.flush()
    }

    private fun writeLzw(indices: ByteArray, minCodeSize: Int) {
        val clearCode = 1 shl minCodeSize
        val eoiCode = clearCode + 1
        var codeSize = minCodeSize + 1
        var nextCode = eoiCode + 1
        var dict = HashMap<Int, Int>()
        fun resetDict() {
            dict = HashMap()
            for (i in 0 until clearCode) dict[i] = i
            nextCode = eoiCode + 1
            codeSize = minCodeSize + 1
        }
        resetDict()
        val block = java.io.ByteArrayOutputStream()
        var bitBuffer = 0; var bitCount = 0
        fun emit(code: Int) {
            bitBuffer = bitBuffer or (code shl bitCount)
            bitCount += codeSize
            while (bitCount >= 8) {
                block.write(bitBuffer and 0xFF)
                bitBuffer = bitBuffer ushr 8; bitCount -= 8
                if (block.size() == 255) {
                    out.write(255); out.write(block.toByteArray()); block.reset()
                }
            }
        }
        emit(clearCode)
        if (indices.isNotEmpty()) {
            var prefix = indices[0].toInt() and 0xFF
            for (i in 1 until indices.size) {
                val k = indices[i].toInt() and 0xFF
                val key = (prefix shl 8) or k
                val existing = dict[key]
                if (existing != null) {
                    prefix = existing
                } else {
                    emit(prefix)
                    if (nextCode < 4096) {
                        dict[key] = nextCode++
                        if (nextCode > (1 shl codeSize) && codeSize < 12) codeSize++
                    } else {
                        emit(clearCode)
                        resetDict()
                    }
                    prefix = k
                }
            }
            emit(prefix)
        }
        emit(eoiCode)
        if (bitCount > 0) {
            block.write(bitBuffer and 0xFF)
        }
        if (block.size() > 0) {
            out.write(block.size()); out.write(block.toByteArray())
        }
    }
}

// ---------- ডাউনলোড ইঞ্জিন (chunk + সমান্তরাল + বিরতি) ----------

/** মোট মাপকে সমান অংশে ভাগ (সমান্তরাল ডাউনলোডের জন্য)। */
fun segmentRanges(total: Long, parts: Int): List<LongRange> {
    if (total <= 0 || parts <= 1) return listOf(0L until max(total, 0L))
    val seg = total / parts
    return (0 until parts).map { i ->
        val start = i * seg
        val end = if (i == parts - 1) total - 1 else (i + 1) * seg - 1
        start..end
    }
}

interface DlControl {
    fun isCancelled(): Boolean
    fun isPaused(): Boolean
    fun onCall(call: Call)
    fun onCallDone(call: Call)
    fun onProgress(done: Long, total: Long)
}

class ChunkDownloader(private val http: OkHttpClient) {

    private fun waitIfPaused(control: DlControl) {
        while (control.isPaused() && !control.isCancelled()) Thread.sleep(250)
        if (control.isCancelled()) throw InterruptedException("cancelled")
    }

    /**
     * v1.2-এর প্রমাণিত পথ: Range chunk করে নামানো (googlevideo-তে Range ছাড়া
     * অনেক সময় 403), client-এর সঙ্গে মিলিয়ে User-Agent বাইরে থেকে আসে।
     * v1.3 যোগ: chunk-এর মাঝে বিরতি (pause) — বিরতিতে সংযোগ ধরে রাখা হয় না।
     */
    fun downloadSequential(url: String, dest: File, ua: String, control: DlControl) {
        dest.parentFile?.mkdirs()
        val chunk = 4L * 1024 * 1024
        var offset = 0L
        var total = -1L
        FileOutputStream(dest).use { sink ->
            while (total < 0 || offset < total) {
                waitIfPaused(control)
                val req = Request.Builder().url(url)
                    .header("User-Agent", ua)
                    .header("Range", "bytes=$offset-${offset + chunk - 1}")
                    .build()
                val call = http.newCall(req)
                control.onCall(call)
                try {
                    call.execute().use { resp ->
                        if (resp.code == 416) { total = offset; return@use }
                        if (!resp.isSuccessful) throw HttpError(resp.code)
                        val body = resp.body ?: throw Exception("empty")
                        if (resp.code == 206) {
                            val range = resp.header("Content-Range") ?: ""
                            Regex("""/(\d+)""").find(range)?.groupValues?.get(1)
                                ?.toLongOrNull()?.let { total = it }
                        } else {
                            val len = body.contentLength()
                            total = if (len > 0) offset + len else Long.MAX_VALUE
                        }
                        var written = 0L
                        val buf = ByteArray(64 * 1024)
                        body.byteStream().use { input ->
                            while (true) {
                                if (control.isCancelled()) throw InterruptedException("cancelled")
                                val read = input.read(buf)
                                if (read == -1) break
                                sink.write(buf, 0, read)
                                written += read
                                control.onProgress(offset + written,
                                    if (total == Long.MAX_VALUE) -1 else total)
                            }
                        }
                        offset += written
                        if (written == 0L) total = offset
                        if (resp.code == 200) total = offset
                    }
                } finally {
                    control.onCallDone(call)
                }
            }
        }
        if (dest.length() == 0L) throw Exception("empty file")
    }

    /**
     * ফাস্ট পথ: ফাইলকে অংশে ভাগ করে একসঙ্গে কয়েকটা সংযোগে নামানো।
     * সার্ভার Range না মানলে বা ফাইল ছোট হলে false ফেরত — তখন সাধারণ পথ চলবে।
     * মাঝপথে ভুল হলে exception — ডাকনেওয়ালা সাধারণ পথে আবার চেষ্টা করে।
     */
    fun downloadParallel(url: String, dest: File, ua: String,
                         control: DlControl, parts: Int = 4): Boolean {
        // আগে মাপ জেনে নাও (Range bytes=0-0)
        val probeReq = Request.Builder().url(url)
            .header("User-Agent", ua).header("Range", "bytes=0-0").build()
        val probeCall = http.newCall(probeReq)
        control.onCall(probeCall)
        val total: Long
        try {
            probeCall.execute().use { resp ->
                if (resp.code == 403 || resp.code == 410) throw HttpError(resp.code)
                if (resp.code != 206) return false
                val range = resp.header("Content-Range") ?: return false
                total = Regex("""/(\d+)""").find(range)?.groupValues?.get(1)
                    ?.toLongOrNull() ?: return false
                resp.body?.bytes()
            }
        } finally {
            control.onCallDone(probeCall)
        }
        if (total < 12L * 1024 * 1024) return false

        dest.parentFile?.mkdirs()
        val ranges = segmentRanges(total, parts)
        val partFiles = ranges.indices.map { File(dest.parentFile, dest.name + ".part$it") }
        val doneBytes = AtomicLong(0)
        val pool = Executors.newFixedThreadPool(parts)
        try {
            val futures = ranges.mapIndexed { idx, range ->
                pool.submit<Unit> {
                    downloadRange(url, ua, range.first, range.last, partFiles[idx],
                        control) { added ->
                        control.onProgress(doneBytes.addAndGet(added), total)
                    }
                }
            }
            var failure: Exception? = null
            for (f in futures) {
                try { f.get() } catch (e: Exception) {
                    if (failure == null) failure = (e.cause as? Exception) ?: e
                }
            }
            if (failure != null) throw failure
            if (control.isCancelled()) throw InterruptedException("cancelled")
            // অংশ জোড়া লাগাও
            FileOutputStream(dest).use { sink ->
                for (pf in partFiles) pf.inputStream().use { it.copyTo(sink, 64 * 1024) }
            }
            if (dest.length() != total) throw Exception("size mismatch")
            return true
        } finally {
            pool.shutdownNow()
            partFiles.forEach { it.delete() }
        }
    }

    private fun downloadRange(url: String, ua: String, start: Long, end: Long,
                              dest: File, control: DlControl,
                              onAdded: (Long) -> Unit) {
        val chunk = 2L * 1024 * 1024
        var offset = start
        FileOutputStream(dest).use { sink ->
            while (offset <= end) {
                waitIfPaused(control)
                val chunkEnd = min(end, offset + chunk - 1)
                val req = Request.Builder().url(url)
                    .header("User-Agent", ua)
                    .header("Range", "bytes=$offset-$chunkEnd")
                    .build()
                val call = http.newCall(req)
                control.onCall(call)
                try {
                    call.execute().use { resp ->
                        if (!resp.isSuccessful) throw HttpError(resp.code)
                        if (resp.code != 206) throw Exception("range not supported")
                        val body = resp.body ?: throw Exception("empty")
                        val buf = ByteArray(64 * 1024)
                        var written = 0L
                        body.byteStream().use { input ->
                            while (true) {
                                if (control.isCancelled()) throw InterruptedException("cancelled")
                                val read = input.read(buf)
                                if (read == -1) break
                                sink.write(buf, 0, read)
                                written += read
                                onAdded(read.toLong())
                            }
                        }
                        if (written == 0L) throw Exception("empty chunk")
                        offset += written
                    }
                } finally {
                    control.onCallDone(call)
                }
            }
        }
    }
}
