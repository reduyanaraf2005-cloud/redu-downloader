package com.redu.downloader

import android.app.Activity
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** NewPipeExtractor-এর জন্য OkHttp-ভিত্তিক downloader। */
class OkDownloader : Downloader() {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    override fun execute(request: org.schabi.newpipe.extractor.downloader.Request): Response {
        val builder = Request.Builder().url(request.url())
        builder.header("User-Agent",
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36")
        request.headers().forEach { (name, values) ->
            values.forEach { builder.addHeader(name, it) }
        }
        val data = request.dataToSend()
        when (request.httpMethod()) {
            "POST" -> builder.post((data ?: ByteArray(0)).toRequestBody(
                "application/json".toMediaTypeOrNull()))
            "HEAD" -> builder.head()
            else -> builder.get()
        }
        client.newCall(builder.build()).execute().use { resp ->
            val headers = resp.headers.toMultimap()
            val body = resp.body?.string() ?: ""
            return Response(resp.code, resp.message, headers, body, resp.request.url.toString())
        }
    }
}

class MainActivity : Activity() {

    private val bg = Color.parseColor("#07130D")
    private val card = Color.parseColor("#0E2417")
    private val gold = Color.parseColor("#E8C15A")
    private val green = Color.parseColor("#2FBF71")
    private val muted = Color.parseColor("#9DB8A8")

    private val executor = Executors.newSingleThreadExecutor()
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var titleView: TextView
    private lateinit var thumb: ImageView
    private lateinit var formatsBox: LinearLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var progressText: TextView
    private lateinit var cancelBtn: Button
    private lateinit var historyBox: LinearLayout

    @Volatile private var currentCall: Call? = null
    @Volatile private var cancelled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NewPipe.init(OkDownloader())
        buildUi()
        handleIntent(intent)
        refreshHistory()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
            val url = extractUrl(text)
            if (url != null) {
                input.setText(url)
                fetchInfo(url)
            }
        }
    }

    private fun extractUrl(text: String): String? =
        Regex("""https?://\S+""").find(text)?.value?.trimEnd(')', ']', '"', '\'')

    // ---------- UI ----------
    private fun rounded(color: Int, radius: Float = 28f): GradientDrawable =
        GradientDrawable().apply { setColor(color); cornerRadius = radius }

    private fun text(s: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = s; textSize = size; setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun button(label: String, bgColor: Int, fg: Int = Color.WHITE): Button =
        Button(this).apply {
            text = label; setTextColor(fg); textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            background = rounded(bgColor)
            stateListAnimator = null
            setPadding(24, 18, 24, 18)
        }

    private fun lp(top: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = top }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(44, 56, 44, 44)
        }

        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val logo = ImageView(this).apply { setImageResource(R.mipmap.ic_launcher) }
        header.addView(logo, LinearLayout.LayoutParams(120, 120))
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(28, 0, 0, 0) }
        titles.addView(text("REDU Downloader", 26f, gold, true))
        titles.addView(text("লিংক দিলেই ডাউনলোড — ভিডিও, গান, ফাইল", 14f, muted))
        header.addView(titles)
        root.addView(header)

        input = EditText(this).apply {
            hint = "এখানে লিংক বসাও (YouTube বা সরাসরি ফাইল)"
            setHintTextColor(muted); setTextColor(Color.WHITE); textSize = 16f
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            background = rounded(card); setPadding(32, 30, 32, 30)
            setSingleLine(false); maxLines = 3
        }
        root.addView(input, lp(40))

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val pasteBtn = button("📋 পেস্ট", card)
        pasteBtn.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(this)?.toString()
            val url = clip?.let { extractUrl(it) } ?: clip
            if (!url.isNullOrBlank()) { input.setText(url); toast("লিংক বসানো হলো") }
            else toast("কপি করা কিছু নেই")
        }
        val fetchBtn = button("তথ্য আনো", green, Color.parseColor("#04150B"))
        fetchBtn.setOnClickListener {
            val url = extractUrl(input.text.toString()) ?: input.text.toString().trim()
            if (url.isBlank()) toast("আগে লিংক বসাও") else fetchInfo(url)
        }
        row.addView(pasteBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { rightMargin = 16 })
        row.addView(fetchBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.4f))
        root.addView(row, lp(20))

        status = text("", 15f, muted)
        root.addView(status, lp(24))

        thumb = ImageView(this).apply {
            adjustViewBounds = true; scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE; background = rounded(card)
        }
        root.addView(thumb, lp(8))

        titleView = text("", 18f, Color.WHITE, true)
        root.addView(titleView, lp(16))

        formatsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(formatsBox, lp(8))

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; visibility = View.GONE
        }
        root.addView(progressBar, lp(24))
        progressText = text("", 15f, gold)
        root.addView(progressText, lp(8))
        cancelBtn = button("✕ বাতিল করো", Color.parseColor("#7A2E2E")).apply {
            visibility = View.GONE
            setOnClickListener { cancelled = true; currentCall?.cancel() }
        }
        root.addView(cancelBtn, lp(12))

        root.addView(text("ইতিহাস", 19f, gold, true), lp(44))
        historyBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(historyBox, lp(10))

        root.addView(text(
            "সৎ সীমা: মূলত YouTube আর সরাসরি ফাইলের লিংক চলে; সব সাইট চলবে না। " +
            "YouTube মাঝে মাঝে বাধা দিতে পারে। 1080p বা তার বেশি মান সাধারণত শব্দ ছাড়া আসে " +
            "(আলাদা audio জোড়া লাগে) — শব্দসহ সর্বোচ্চ মানটা \"শব্দসহ\" লিখে দেওয়া আছে। " +
            "প্রাইভেট ভিডিও নামানো যায় না। ফাইল যাবে Downloads/REDU Downloader ফোল্ডারে।",
            13f, muted), lp(44))

        setContentView(ScrollView(this).apply { setBackgroundColor(bg); addView(root) })
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun setStatus(s: String) = runOnUiThread { status.text = s }

    // ---------- তথ্য আনা ----------
    private fun isDirectFile(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return listOf(".mp4", ".mkv", ".webm", ".mp3", ".m4a", ".wav", ".ogg", ".opus",
            ".jpg", ".jpeg", ".png", ".gif", ".webp", ".zip", ".rar", ".pdf", ".apk")
            .any { path.endsWith(it) }
    }

    private fun fetchInfo(url: String) {
        formatsBox.removeAllViews()
        titleView.text = ""
        thumb.visibility = View.GONE
        if (isDirectFile(url)) {
            val name = Uri.parse(url).lastPathSegment ?: "file"
            titleView.text = name
            setStatus("সরাসরি ফাইলের লিংক — নামাতে চাপ দাও")
            addFormatButton("⬇️ ফাইল নামাও — $name") { download(url, name, null) }
            return
        }
        setStatus("তথ্য আনা হচ্ছে… একটু অপেক্ষা করো")
        executor.execute {
            try {
                val info = StreamInfo.getInfo(url)
                runOnUiThread { showInfo(info) }
            } catch (e: Exception) {
                runOnUiThread {
                    setStatus("এই লিংক থেকে তথ্য আনা গেল না। YouTube লিংক ঠিক আছে কিনা দেখো, " +
                        "অথবা সরাসরি ফাইলের লিংক দাও। (${e.javaClass.simpleName})")
                    addFormatButton("⬇️ তবু সরাসরি ফাইল হিসেবে নামাও") {
                        val name = Uri.parse(url).lastPathSegment?.takeIf { it.contains('.') } ?: "download.bin"
                        download(url, name, null)
                    }
                }
            }
        }
    }

    private fun showInfo(info: StreamInfo) {
        setStatus("")
        titleView.text = info.name
        info.thumbnails.maxByOrNull { it.width }?.url?.let { loadThumb(it) }
        formatsBox.removeAllViews()

        val safeTitle = sanitize(info.name)
        val videos = info.videoStreams
            .filter { it.content.isNotBlank() && it.isUrl }
            .sortedByDescending { it.height }

        val withAudio = videos.filter { !it.isVideoOnly }
            .distinctBy { it.height }
        val videoOnly = videos.filter { it.isVideoOnly && it.height > (withAudio.maxOfOrNull { v -> v.height } ?: 0) }
            .distinctBy { it.height }

        if (withAudio.isNotEmpty()) {
            formatsBox.addView(text("🎬 ভিডিও (শব্দসহ)", 16f, gold, true), lp(16))
            withAudio.forEach { s ->
                val ext = s.format?.suffix ?: "mp4"
                addFormatButton("⬇️ ${s.resolution} — শব্দসহ ($ext)") {
                    download(s.content, "$safeTitle ${s.height}p.$ext", s.format?.mimeType)
                }
            }
        }
        if (videoOnly.isNotEmpty()) {
            formatsBox.addView(text("🎬 বেশি মান (শব্দ ছাড়া — audio আলাদা)", 16f, gold, true), lp(20))
            videoOnly.forEach { s ->
                val ext = s.format?.suffix ?: "mp4"
                addFormatButton("⬇️ ${s.resolution} — শব্দ ছাড়া ($ext)") {
                    download(s.content, "$safeTitle ${s.height}p (no audio).$ext", s.format?.mimeType)
                }
            }
        }

        val audios = info.audioStreams
            .filter { it.content.isNotBlank() && it.isUrl }
            .sortedByDescending { it.averageBitrate }
            .distinctBy { (it.format?.suffix ?: "") + it.averageBitrate }
            .take(4)
        if (audios.isNotEmpty()) {
            formatsBox.addView(text("🎵 গান / অডিও", 16f, gold, true), lp(20))
            audios.forEach { s ->
                val ext = s.format?.suffix ?: "m4a"
                val kbps = if (s.averageBitrate > 0) " ${s.averageBitrate}kbps" else ""
                addFormatButton("⬇️ অডিও$kbps ($ext)") {
                    download(s.content, "$safeTitle.$ext", s.format?.mimeType)
                }
            }
        }
        if (withAudio.isEmpty() && videoOnly.isEmpty() && audios.isEmpty()) {
            setStatus("কোনো ডাউনলোডযোগ্য format পাওয়া গেল না।")
        }
    }

    private fun loadThumb(url: String) {
        executor.execute {
            try {
                http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    val bytes = resp.body?.bytes() ?: return@use
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    runOnUiThread { thumb.setImageBitmap(bmp); thumb.visibility = View.VISIBLE }
                }
            } catch (_: Exception) { }
        }
    }

    private fun addFormatButton(label: String, action: () -> Unit) {
        val b = button(label, card)
        b.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        b.setOnClickListener { action() }
        formatsBox.addView(b, lp(12))
    }

    private fun sanitize(name: String): String =
        name.replace(Regex("""[\\/:*?"<>|]"""), " ").trim().take(80).ifBlank { "REDU Download" }

    // ---------- ডাউনলোড ----------
    private fun download(url: String, fileName: String, mime: String?) {
        if (currentCall != null) { toast("একটা ডাউনলোড চলছে — আগে শেষ হোক বা বাতিল করো"); return }
        cancelled = false
        progressBar.visibility = View.VISIBLE
        progressBar.progress = 0
        cancelBtn.visibility = View.VISIBLE
        progressText.text = "ডাউনলোড শুরু হচ্ছে… $fileName"

        executor.execute {
            var out: OutputStream? = null
            var mediaUri: Uri? = null
            var legacyFile: File? = null
            try {
                val req = Request.Builder().url(url)
                    .header("User-Agent",
                        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36")
                    .build()
                val call = http.newCall(req)
                currentCall = call
                call.execute().use { resp ->
                    if (!resp.isSuccessful) throw Exception("সার্ভার ${resp.code} দিল")
                    val body = resp.body ?: throw Exception("ফাঁকা উত্তর")
                    val total = body.contentLength()
                    val type = mime ?: resp.header("Content-Type")?.substringBefore(';')
                        ?: "application/octet-stream"

                    if (Build.VERSION.SDK_INT >= 29) {
                        val values = ContentValues().apply {
                            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                            put(MediaStore.Downloads.MIME_TYPE, type)
                            put(MediaStore.Downloads.RELATIVE_PATH,
                                Environment.DIRECTORY_DOWNLOADS + "/REDU Downloader")
                            put(MediaStore.Downloads.IS_PENDING, 1)
                        }
                        mediaUri = contentResolver.insert(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                            ?: throw Exception("ফাইল তৈরি করা গেল না")
                        out = contentResolver.openOutputStream(mediaUri!!)
                    } else {
                        val dir = File(Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_DOWNLOADS), "REDU Downloader")
                        dir.mkdirs()
                        legacyFile = File(dir, fileName)
                        out = FileOutputStream(legacyFile)
                    }

                    val sink = out ?: throw Exception("ফাইল খোলা গেল না")
                    var done = 0L
                    val buf = ByteArray(64 * 1024)
                    body.byteStream().use { inputStream ->
                        while (true) {
                            if (cancelled) throw InterruptedException("বাতিল")
                            val read = inputStream.read(buf)
                            if (read == -1) break
                            sink.write(buf, 0, read)
                            done += read
                            val pct = if (total > 0) (done * 100 / total).toInt() else -1
                            runOnUiThread {
                                if (pct >= 0) {
                                    progressBar.progress = pct
                                    progressText.text = "নামছে… $pct%  (${mb(done)} / ${mb(total)})"
                                } else {
                                    progressText.text = "নামছে… ${mb(done)}"
                                }
                            }
                        }
                    }
                    sink.flush(); sink.close(); out = null

                    if (mediaUri != null && Build.VERSION.SDK_INT >= 29) {
                        val values = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                        contentResolver.update(mediaUri!!, values, null, null)
                    }
                    saveHistory(fileName)
                    runOnUiThread {
                        progressBar.progress = 100
                        progressText.text = "✅ হয়ে গেছে! Downloads/REDU Downloader ফোল্ডারে আছে: $fileName"
                        toast("ডাউনলোড শেষ ✅")
                        refreshHistory()
                    }
                }
            } catch (e: Exception) {
                try { out?.close() } catch (_: Exception) { }
                mediaUri?.let { try { contentResolver.delete(it, null, null) } catch (_: Exception) { } }
                legacyFile?.delete()
                runOnUiThread {
                    progressText.text = if (cancelled) "বাতিল করা হলো।"
                        else "ডাউনলোড হলো না: ${e.message ?: e.javaClass.simpleName} — আবার চেষ্টা করো।"
                }
            } finally {
                currentCall = null
                runOnUiThread { cancelBtn.visibility = View.GONE }
            }
        }
    }

    private fun mb(bytes: Long): String =
        if (bytes < 1024 * 1024) "${bytes / 1024} KB"
        else String.format("%.1f MB", bytes / 1048576.0)

    // ---------- ইতিহাস ----------
    private fun saveHistory(fileName: String) {
        val prefs = getSharedPreferences("history", Context.MODE_PRIVATE)
        val old = prefs.getString("items", "") ?: ""
        val items = (listOf(fileName) + old.split("\n").filter { it.isNotBlank() })
            .distinct().take(30)
        prefs.edit().putString("items", items.joinToString("\n")).apply()
    }

    private fun refreshHistory() {
        historyBox.removeAllViews()
        val items = (getSharedPreferences("history", Context.MODE_PRIVATE)
            .getString("items", "") ?: "").split("\n").filter { it.isNotBlank() }
        if (items.isEmpty()) {
            historyBox.addView(text("এখনো কিছু নামানো হয়নি।", 14f, muted), lp(6))
            return
        }
        items.forEach { name ->
            historyBox.addView(text("•  $name", 14f, Color.WHITE), lp(8))
        }
    }
}
