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
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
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
        builder.header("User-Agent", UA)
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

    companion object {
        const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    }
}

class MainActivity : Activity() {

    private val bg = Color.parseColor("#06120C")
    private val card = Color.parseColor("#0E2417")
    private val card2 = Color.parseColor("#12301E")
    private val gold = Color.parseColor("#E8C15A")
    private val green = Color.parseColor("#2FBF71")
    private val darkOnGreen = Color.parseColor("#04150B")
    private val muted = Color.parseColor("#9DB8A8")

    private val executor = Executors.newCachedThreadPool()
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var resultCard: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var metaView: TextView
    private lateinit var thumb: ImageView
    private lateinit var formatsBox: LinearLayout
    private lateinit var searchBox: LinearLayout
    private lateinit var progressCard: LinearLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var progressText: TextView
    private lateinit var cancelBtn: Button
    private lateinit var historyBox: LinearLayout

    @Volatile private var currentCall: Call? = null
    @Volatile private var cancelled = false
    @Volatile private var downloading = false
    private var currentSourceUrl: String = ""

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

    // ---------- UI সাহায্য ----------
    private fun rounded(color: Int, radius: Float = 30f, stroke: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(color); cornerRadius = radius
            if (stroke != 0) setStroke(2, stroke)
        }

    private fun text(s: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = s; textSize = size; setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun button(label: String, bgColor: Int, fg: Int = Color.WHITE, size: Float = 16f): Button =
        Button(this).apply {
            text = label; setTextColor(fg); textSize = size
            typeface = Typeface.DEFAULT_BOLD
            background = rounded(bgColor)
            stateListAnimator = null
            setPadding(28, 22, 28, 22)
            isAllCaps = false
        }

    private fun gradient(c1: Int, c2: Int, radius: Float = 34f): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(c1, c2))
            .apply { cornerRadius = radius }

    private fun pill(label: String, fg: Int): TextView = text(label, 12f, fg, true).apply {
        background = rounded(Color.parseColor("#0A1F13"), 40f, Color.parseColor("#8A6D2F"))
        setPadding(22, 10, 22, 10)
    }

    private fun bigButton(label: String, bgColor: Int, fg: Int): Button =
        button(label, bgColor, fg, 19f).apply { setPadding(28, 34, 28, 34) }

    private fun lp(top: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = top }

    private fun bn(n: Int): String = n.toString().map { c ->
        if (c.isDigit()) "০১২৩৪৫৬৭৮৯"[c - '0'] else c
    }.joinToString("")

    private fun durationText(sec: Long): String {
        if (sec <= 0) return ""
        val m = sec / 60; val s = sec % 60
        return if (m >= 60) "${bn((m / 60).toInt())}:${bn((m % 60).toInt())}:${bn(s.toInt())}"
        else "${bn(m.toInt())}:${s.toString().padStart(2, '0').map { "০১২৩৪৫৬৭৮৯"[it - '0'] }.joinToString("")}"
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#0A2013"), bg))
            setPadding(44, 56, 44, 48)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(ImageView(this).apply { setImageResource(R.mipmap.ic_launcher) },
            LinearLayout.LayoutParams(130, 130))
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(28, 0, 0, 0)
        }
        val appTitle = text("", 27f, Color.WHITE, true)
        appTitle.text = android.text.SpannableString("REDU Downloader").apply {
            setSpan(android.text.style.ForegroundColorSpan(gold), 5, length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        titles.addView(appTitle)
        titles.addView(text("ভিডিও ও গান দ্রুত ডাউনলোড করুন", 15f,
            Color.parseColor("#7FD6A4"), true))
        titles.addView(text("Fast • Safe • HD Quality  •  v1.1", 12f, muted))
        header.addView(titles)
        root.addView(header)

        val linkCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.parseColor("#081A10"), 38f,
                Color.parseColor("#8A6D2F"))
            setPadding(28, 28, 28, 28)
        }
        val linkHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        linkHead.addView(text("🔗 লিংক পেস্ট করুন", 18f, Color.WHITE, true),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        linkHead.addView(pill("● YouTube • Facebook • TikTok", gold))
        linkCard.addView(linkHead)

        input = EditText(this).apply {
            hint = "এখানে লিংক বসাও, অথবা গান/ভিডিওর নাম লেখো…"
            setHintTextColor(muted); setTextColor(Color.WHITE); textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT
            background = rounded(Color.parseColor("#04120B"), 28f,
                Color.parseColor("#1E4A2E"))
            setPadding(32, 32, 32, 32)
            setSingleLine(false); maxLines = 3
        }
        linkCard.addView(input, lp(22))

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val pasteBtn = button("📋 পেস্ট করুন", Color.parseColor("#0A1F13"), gold).apply {
            background = rounded(Color.parseColor("#0A1F13"), 30f,
                Color.parseColor("#8A6D2F"))
        }
        pasteBtn.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(this)?.toString()
            val url = clip?.let { extractUrl(it) } ?: clip
            if (!url.isNullOrBlank()) { input.setText(url); toast("লিংক বসানো হলো") }
            else toast("কপি করা কিছু নেই")
        }
        val clearBtn = button("🗑 মুছুন", Color.parseColor("#0A1F13"), muted).apply {
            background = rounded(Color.parseColor("#0A1F13"), 30f,
                Color.parseColor("#1E4A2E"))
            setOnClickListener { input.setText("") }
        }
        row.addView(pasteBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { rightMargin = 16 })
        row.addView(clearBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        linkCard.addView(row, lp(18))
        root.addView(linkCard, lp(40))

        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("▶ YouTube", "f Facebook", "♪ TikTok", "◎ Instagram").forEachIndexed { i, label ->
            chips.addView(pill(label, Color.WHITE),
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                    .apply { if (i > 0) leftMargin = 12 })
        }
        root.addView(chips, lp(20))

        val goBtn = bigButton("⬇  ডাউনলোড করুন  »", green, Color.WHITE).apply {
            background = gradient(Color.parseColor("#1DB954"),
                Color.parseColor("#0B6B34"), 36f)
            textSize = 21f
            setPadding(28, 40, 28, 40)
            setOnClickListener { onGo() }
        }
        root.addView(goBtn, lp(22))

        status = text("", 15f, muted)
        root.addView(status, lp(24))

        // ফলাফল কার্ড: থাম্বনেইল + নাম + বড় বোতাম
        resultCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(card, 36f, Color.parseColor("#1E4A2E"))
            setPadding(28, 28, 28, 28)
            visibility = View.GONE
        }
        thumb = ImageView(this).apply {
            adjustViewBounds = true; scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE; background = rounded(card2)
        }
        resultCard.addView(thumb, LinearLayout.LayoutParams(MATCH_PARENT, 480))
        titleView = text("", 19f, Color.WHITE, true)
        resultCard.addView(titleView, lp(20))
        metaView = text("", 14f, muted)
        resultCard.addView(metaView, lp(6))
        formatsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        resultCard.addView(formatsBox, lp(10))
        root.addView(resultCard, lp(10))

        searchBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(searchBox, lp(6))

        // অগ্রগতি কার্ড
        progressCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(card, 36f, Color.parseColor("#1E4A2E"))
            setPadding(28, 28, 28, 28)
            visibility = View.GONE
        }
        progressText = text("", 16f, gold, true)
        progressCard.addView(progressText)
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressDrawable = rounded(green, 12f)
        }
        progressCard.addView(progressBar, LinearLayout.LayoutParams(MATCH_PARENT, 36).apply { topMargin = 18 })
        cancelBtn = button("✕ বাতিল করো", Color.parseColor("#7A2E2E")).apply {
            visibility = View.GONE
            setOnClickListener { cancelled = true; currentCall?.cancel() }
        }
        progressCard.addView(cancelBtn, lp(18))
        root.addView(progressCard, lp(26))

        root.addView(text("সাম্প্রতিক ডাউনলোড", 20f, Color.WHITE, true), lp(48))
        historyBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(historyBox, lp(10))

        root.addView(text(
            "সৎ সীমা: YouTube আর সরাসরি ফাইল সবচেয়ে ভালো চলে। Facebook/TikTok/Instagram " +
            "চেষ্টা করা হয় — পাবলিক ভিডিও হলে কখনো চলে, প্রাইভেট বা লগইন লাগলে চলবে না। " +
            "সর্বোচ্চ মান (1080p+) সাধারণত শব্দ ছাড়া আসে, বোতামেই লিখে দেওয়া থাকে। " +
            "ফাইল যাবে Downloads/REDU Downloader ফোল্ডারে।",
            13f, muted), lp(46))

        setContentView(ScrollView(this).apply { setBackgroundColor(bg); addView(root) })
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun setStatus(s: String) = runOnUiThread { status.text = s }

    private fun onGo() {
        val raw = input.text.toString().trim()
        if (raw.isBlank()) { toast("আগে লিংক বা নাম লেখো"); return }
        val url = extractUrl(raw)
        if (url != null) fetchInfo(url) else searchYouTube(raw)
    }

    // ---------- নাম খুঁজে ডাউনলোড ----------
    private fun searchYouTube(query: String) {
        resultCard.visibility = View.GONE
        searchBox.removeAllViews()
        setStatus("🔍 খোঁজা হচ্ছে: $query …")
        executor.execute {
            try {
                val handler = ServiceList.YouTube.searchQHFactory.fromQuery(query)
                val info = SearchInfo.getInfo(ServiceList.YouTube, handler)
                val items = info.relatedItems.filterIsInstance<StreamInfoItem>().take(15)
                runOnUiThread {
                    if (items.isEmpty()) setStatus("কিছু পাওয়া গেল না। অন্য নাম লিখে দেখো।")
                    else {
                        setStatus("একটাতে চাপ দাও 👇")
                        items.forEach { item -> addSearchRow(item) }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    setStatus("খোঁজা গেল না। ইন্টারনেট দেখো, আবার চেষ্টা করো। (${e.javaClass.simpleName})")
                }
            }
        }
    }

    private fun addSearchRow(item: StreamInfoItem) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(card, 28f)
            setPadding(20, 20, 20, 20)
            isClickable = true
            setOnClickListener {
                input.setText(item.url)
                searchBox.removeAllViews()
                fetchInfo(item.url)
            }
        }
        val img = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(card2, 18f)
        }
        row.addView(img, LinearLayout.LayoutParams(300, 170))
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(24, 0, 0, 0)
        }
        col.addView(text(item.name, 16f, Color.WHITE, true))
        val meta = listOfNotNull(
            item.uploaderName?.takeIf { it.isNotBlank() },
            durationText(item.duration).takeIf { it.isNotBlank() }?.let { "⏱ $it" }
        ).joinToString("  •  ")
        if (meta.isNotBlank()) col.addView(text(meta, 13f, muted), lp(8))
        row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        searchBox.addView(row, lp(14))
        item.thumbnails.maxByOrNull { it.width }?.url?.let { loadInto(img, it) }
    }

    // ---------- তথ্য আনা ----------
    private fun isDirectFile(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return listOf(".mp4", ".mkv", ".webm", ".mp3", ".m4a", ".wav", ".ogg", ".opus",
            ".jpg", ".jpeg", ".png", ".gif", ".webp", ".zip", ".rar", ".pdf", ".apk")
            .any { path.endsWith(it) }
    }

    private fun isSocial(url: String): Boolean {
        val u = url.lowercase()
        return listOf("facebook.com", "fb.watch", "fb.com", "tiktok.com",
            "instagram.com", "instagr.am").any { u.contains(it) }
    }

    private fun fetchInfo(url: String) {
        currentSourceUrl = url
        searchBox.removeAllViews()
        formatsBox.removeAllViews()
        titleView.text = ""; metaView.text = ""
        thumb.visibility = View.GONE
        resultCard.visibility = View.GONE

        if (isDirectFile(url)) {
            val name = Uri.parse(url).lastPathSegment ?: "file"
            resultCard.visibility = View.VISIBLE
            titleView.text = name
            setStatus("সরাসরি ফাইলের লিংক — নামাতে চাপ দাও")
            addBig("⬇️ ফাইল নামাও", green, darkOnGreen) { download(url, name, null) }
            return
        }
        setStatus("তথ্য আনা হচ্ছে… একটু অপেক্ষা করো")
        executor.execute {
            try {
                val info = StreamInfo.getInfo(url)
                runOnUiThread { showInfo(info) }
            } catch (e: Exception) {
                // Extractor পারল না — Facebook/TikTok/Instagram হলে পেজ থেকে চেষ্টা
                if (isSocial(url)) trySocial(url)
                else runOnUiThread {
                    setStatus("এই লিংক থেকে তথ্য আনা গেল না। লিংক ঠিক আছে কিনা দেখো। " +
                        "(${e.javaClass.simpleName})")
                    resultCard.visibility = View.VISIBLE
                    titleView.text = "তবু চেষ্টা করবে?"
                    addBig("⬇️ সরাসরি ফাইল হিসেবে নামাও", card2, Color.WHITE) {
                        val name = Uri.parse(url).lastPathSegment
                            ?.takeIf { it.contains('.') } ?: "download.bin"
                        download(url, name, null)
                    }
                }
            }
        }
    }

    /** Facebook/TikTok/Instagram: পাবলিক পেজের HTML থেকে ভিডিও লিংক খোঁজা (যতটা সম্ভব)। */
    private fun trySocial(url: String) {
        try {
            val req = Request.Builder().url(url)
                .header("User-Agent", OkDownloader.UA)
                .header("Accept-Language", "en-US,en;q=0.9,bn;q=0.8")
                .build()
            http.newCall(req).execute().use { resp ->
                val html = resp.body?.string() ?: ""
                val video = findSocialVideo(html)
                val title = metaContent(html, "og:title") ?: "ভিডিও"
                val image = metaContent(html, "og:image")
                runOnUiThread {
                    if (video != null) {
                        setStatus("")
                        resultCard.visibility = View.VISIBLE
                        titleView.text = title
                        metaView.text = "পাবলিক ভিডিও পাওয়া গেছে ✅"
                        image?.let { loadInto(thumb, it); thumb.visibility = View.VISIBLE }
                        formatsBox.removeAllViews()
                        addBig("🎬 ভিডিও নামাও", green, darkOnGreen) {
                            download(video, sanitize(title) + ".mp4", "video/mp4")
                        }
                    } else {
                        setStatus("এই লিংক থেকে ভিডিও আনা গেল না 😔 প্রাইভেট হলে বা লগইন " +
                            "লাগলে নামানো যায় না। পাবলিক ভিডিওর লিংক দিয়ে আবার দেখো, " +
                            "অথবা YouTube লিংক/নাম দাও।")
                    }
                }
            }
        } catch (e: Exception) {
            runOnUiThread {
                setStatus("এই লিংক থেকে ভিডিও আনা গেল না 😔 প্রাইভেট/লগইন লাগলে চলবে না। " +
                    "YouTube লিংক বা নাম দিয়ে দেখো।")
            }
        }
    }

    private fun metaContent(html: String, prop: String): String? {
        val patterns = listOf(
            Regex("""<meta[^>]+property=["']$prop["'][^>]+content=["']([^"']+)["']"""),
            Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+property=["']$prop["']"""),
            Regex("""<meta[^>]+name=["']$prop["'][^>]+content=["']([^"']+)["']""")
        )
        for (p in patterns) p.find(html)?.groupValues?.get(1)?.let { return unescape(it) }
        return null
    }

    private fun findSocialVideo(html: String): String? {
        metaContent(html, "og:video:secure_url")?.let { return it }
        metaContent(html, "og:video:url")?.let { return it }
        metaContent(html, "og:video")?.let { if (it.startsWith("http")) return it }
        metaContent(html, "twitter:player:stream")?.let { return it }
        val keys = listOf(
            "playable_url_quality_hd", "playable_url", "browser_native_hd_url",
            "browser_native_sd_url", "downloadAddr", "playAddr", "video_url",
            "contentUrl", "hd_src", "sd_src"
        )
        for (k in keys) {
            Regex(""""$k"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.get(1)?.let {
                val u = unescape(it)
                if (u.startsWith("http")) return u
            }
        }
        return null
    }

    private fun unescape(s: String): String = s
        .replace("\\u0026", "&").replace("\\u002F", "/").replace("\\/", "/")
        .replace("&amp;", "&").replace("\\u003C", "<").replace("\\u003E", ">")

    private fun showInfo(info: StreamInfo) {
        setStatus("")
        resultCard.visibility = View.VISIBLE
        titleView.text = info.name
        val meta = listOfNotNull(
            info.uploaderName?.takeIf { it.isNotBlank() },
            durationText(info.duration).takeIf { it.isNotBlank() }?.let { "⏱ $it" }
        ).joinToString("  •  ")
        metaView.text = meta
        info.thumbnails.maxByOrNull { it.width }?.url?.let {
            loadInto(thumb, it); thumb.visibility = View.VISIBLE
        }
        formatsBox.removeAllViews()

        val safeTitle = sanitize(info.name)
        val videos = info.videoStreams
            .filter { it.content.isNotBlank() && it.isUrl }
            .sortedByDescending { it.height }
        val withAudio = videos.filter { !it.isVideoOnly }.distinctBy { it.height }
        val videoOnly = videos.filter { it.isVideoOnly }.distinctBy { it.height }
        val audios = info.audioStreams
            .filter { it.content.isNotBlank() && it.isUrl }
            .sortedByDescending { it.averageBitrate }
            .distinctBy { (it.format?.suffix ?: "") + it.averageBitrate }

        val qHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        qHead.addView(text("🎬 ভিডিও কোয়ালিটি বেছে নিন", 17f, Color.WHITE, true),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        qHead.addView(pill("MP4", gold))
        formatsBox.addView(qHead, lp(22))

        // ১) ভিডিও আগে — শব্দসহ সেরা সাধারণ মান (৭২০p পর্যন্ত)
        val mainVideo = withAudio.firstOrNull { it.height <= 720 } ?: withAudio.firstOrNull()
        if (mainVideo != null) {
            val ext = mainVideo.format?.suffix ?: "mp4"
            addBigStyled("🎬 ভিডিও ${bn(mainVideo.height)}p (শব্দসহ)  •  HD", Color.WHITE,
                gradient(Color.parseColor("#1DB954"), Color.parseColor("#0B6B34"))) {
                download(mainVideo.content, "$safeTitle ${mainVideo.height}p.$ext",
                    mainVideo.format?.mimeType)
            }
        }
        // ২) সর্বোচ্চ মান — মূল বোতামের চেয়ে বেশি হলেই (এক অপশন দুই জায়গায় নয়)
        val best = videos.firstOrNull()
        if (best != null && (mainVideo == null || best.height > mainVideo.height)) {
            val ext = best.format?.suffix ?: "mp4"
            val note = if (best.isVideoOnly) " (শব্দ ছাড়া)" else " (শব্দসহ)"
            addBigStyled("🏆 সর্বোচ্চ মান ${bn(best.height)}p$note  •  Full HD", darkOnGreen,
                gradient(Color.parseColor("#F2D27C"), Color.parseColor("#C9962E"))) {
                download(best.content,
                    "$safeTitle ${best.height}p${if (best.isVideoOnly) " (no audio)" else ""}.$ext",
                    best.format?.mimeType)
            }
        }
        // ৩) গান / অডিও পরে
        val mainAudio = audios.firstOrNull()
        if (mainAudio != null) {
            val ext = mainAudio.format?.suffix ?: "m4a"
            addBigStyled("🎵 গান ডাউনলোড (অডিও)", gold,
                rounded(Color.parseColor("#0A1F13"), 34f, Color.parseColor("#8A6D2F"))) {
                download(mainAudio.content, "$safeTitle.$ext", mainAudio.format?.mimeType)
            }
        }

        if (mainVideo == null && best == null && mainAudio == null) {
            setStatus("কোনো ডাউনলোডযোগ্য format পাওয়া গেল না।")
            return
        }

        // বিস্তারিত মান — ছোট করে, চাইলে খুলবে; ভিডিও আগে, গান পরে
        val detail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
        }
        val toggle = button("আরও মান দেখাও ▾", card, muted, 14f)
        toggle.setOnClickListener {
            val open = detail.visibility == View.VISIBLE
            detail.visibility = if (open) View.GONE else View.VISIBLE
            toggle.text = if (open) "আরও মান দেখাও ▾" else "কম দেখাও ▴"
        }
        formatsBox.addView(toggle, lp(18))

        if (withAudio.isNotEmpty()) {
            detail.addView(text("🎬 ভিডিও (শব্দসহ)", 15f, gold, true), lp(16))
            withAudio.forEach { s ->
                val ext = s.format?.suffix ?: "mp4"
                detail.addView(smallBtn("⬇️ ${bn(s.height)}p — শব্দসহ ($ext)") {
                    download(s.content, "$safeTitle ${s.height}p.$ext", s.format?.mimeType)
                }, lp(10))
            }
        }
        val higherOnly = videoOnly.filter {
            it.height > (withAudio.maxOfOrNull { v -> v.height } ?: 0)
        }
        if (higherOnly.isNotEmpty()) {
            detail.addView(text("🏆 বেশি মান (শব্দ ছাড়া)", 15f, gold, true), lp(18))
            higherOnly.forEach { s ->
                val ext = s.format?.suffix ?: "mp4"
                detail.addView(smallBtn("⬇️ ${bn(s.height)}p — শব্দ ছাড়া ($ext)") {
                    download(s.content, "$safeTitle ${s.height}p (no audio).$ext",
                        s.format?.mimeType)
                }, lp(10))
            }
        }
        if (audios.isNotEmpty()) {
            detail.addView(text("🎵 গান / অডিও", 15f, gold, true), lp(18))
            audios.take(4).forEach { s ->
                val ext = s.format?.suffix ?: "m4a"
                val kbps = if (s.averageBitrate > 0) " ${bn(s.averageBitrate)}kbps" else ""
                detail.addView(smallBtn("⬇️ অডিও$kbps ($ext)") {
                    download(s.content, "$safeTitle.$ext", s.format?.mimeType)
                }, lp(10))
            }
        }
        formatsBox.addView(detail)
    }

    private fun addBig(label: String, bgColor: Int, fg: Int, action: () -> Unit) {
        val b = bigButton(label, bgColor, fg)
        b.setOnClickListener { action() }
        formatsBox.addView(b, lp(16))
    }

    private fun addBigStyled(label: String, fg: Int,
                             bgDrawable: android.graphics.drawable.Drawable,
                             action: () -> Unit) {
        val b = bigButton(label, card2, fg)
        b.background = bgDrawable
        b.setOnClickListener { action() }
        formatsBox.addView(b, lp(16))
    }

    private fun smallBtn(label: String, action: () -> Unit): Button {
        val b = button(label, card2, Color.WHITE, 15f)
        b.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        b.setOnClickListener { action() }
        return b
    }

    private fun loadInto(img: ImageView, url: String) {
        img.tag = url
        executor.execute {
            try {
                http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    val bytes = resp.body?.bytes() ?: return@use
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    runOnUiThread { if (img.tag == url && bmp != null) img.setImageBitmap(bmp) }
                }
            } catch (_: Exception) { }
        }
    }

    private fun sanitize(name: String): String =
        name.replace(Regex("""[\\/:*?"<>|]"""), " ").trim().take(80).ifBlank { "REDU Download" }

    // ---------- ডাউনলোড ----------
    private fun download(url: String, fileName: String, mime: String?) {
        if (downloading) { toast("একটা ডাউনলোড চলছে — আগে শেষ হোক বা বাতিল করো"); return }
        downloading = true
        cancelled = false
        val source = currentSourceUrl
        runOnUiThread {
            progressCard.visibility = View.VISIBLE
            progressBar.progress = 0
            cancelBtn.visibility = View.VISIBLE
            progressText.text = "ডাউনলোড শুরু হচ্ছে…\n$fileName"
        }

        executor.execute {
            var out: OutputStream? = null
            var mediaUri: Uri? = null
            var legacyFile: File? = null
            try {
                val req = Request.Builder().url(url)
                    .header("User-Agent", OkDownloader.UA)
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
                    var lastUi = 0L
                    val start = System.currentTimeMillis()
                    val buf = ByteArray(64 * 1024)
                    body.byteStream().use { inputStream ->
                        while (true) {
                            if (cancelled) throw InterruptedException("বাতিল")
                            val read = inputStream.read(buf)
                            if (read == -1) break
                            sink.write(buf, 0, read)
                            done += read
                            val now = System.currentTimeMillis()
                            if (now - lastUi > 300) {
                                lastUi = now
                                val pct = if (total > 0) (done * 100 / total).toInt() else -1
                                val secs = (now - start) / 1000.0
                                val speed = if (secs > 0.5) done / secs else 0.0
                                runOnUiThread {
                                    if (pct >= 0) {
                                        progressBar.progress = pct
                                        progressText.text = "নামছে… ${bn(pct)}%  " +
                                            "(${mb(done)} / ${mb(total)})" +
                                            if (speed > 0) "\nগতি ${mb(speed.toLong())}/সে" else ""
                                    } else {
                                        progressText.text = "নামছে… ${mb(done)}" +
                                            if (speed > 0) "  •  গতি ${mb(speed.toLong())}/সে" else ""
                                    }
                                }
                            }
                        }
                    }
                    sink.flush(); sink.close(); out = null

                    if (mediaUri != null && Build.VERSION.SDK_INT >= 29) {
                        val values = ContentValues().apply {
                            put(MediaStore.Downloads.IS_PENDING, 0)
                        }
                        contentResolver.update(mediaUri!!, values, null, null)
                    }
                    saveHistory(fileName, source, mediaUri?.toString() ?: "")
                    runOnUiThread {
                        progressBar.progress = 100
                        progressText.text = "✅ হয়ে গেছে!\nDownloads/REDU Downloader: $fileName"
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
                downloading = false
                runOnUiThread { cancelBtn.visibility = View.GONE }
            }
        }
    }

    private fun mb(bytes: Long): String =
        if (bytes < 1024 * 1024) "${bn((bytes / 1024).toInt())} KB"
        else String.format("%.1f MB", bytes / 1048576.0)

    // ---------- ইতিহাস: নাম | উৎস লিংক | ফাইলের Uri ----------
    private fun saveHistory(fileName: String, source: String, uri: String) {
        val prefs = getSharedPreferences("history", Context.MODE_PRIVATE)
        val old = (prefs.getString("items", "") ?: "")
            .split("\n").filter { it.isNotBlank() }
        val entry = listOf(fileName.replace("|", " "), source, uri).joinToString("|")
        val items = (listOf(entry) + old)
            .distinctBy { it.substringBefore("|") }.take(30)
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
        items.forEach { line ->
            val parts = line.split("|")
            val name = parts.getOrNull(0) ?: line
            val source = parts.getOrNull(1) ?: ""
            val uri = parts.getOrNull(2) ?: ""

            val cardRow = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(card, 26f)
                setPadding(24, 20, 24, 20)
            }
            cardRow.addView(text("✅  $name", 15f, Color.WHITE))
            if (uri.isNotBlank() || source.isNotBlank()) {
                val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                if (uri.isNotBlank()) {
                    val open = button("▶ খোলো", green, darkOnGreen, 14f)
                    open.setOnClickListener { openFile(uri) }
                    btnRow.addView(open, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                        .apply { rightMargin = 12 })
                }
                if (source.isNotBlank()) {
                    val again = button("↻ আবার নামাও", card2, Color.WHITE, 14f)
                    again.setOnClickListener {
                        input.setText(source)
                        fetchInfo(source)
                        toast("আবার আনা হচ্ছে…")
                    }
                    btnRow.addView(again, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                }
                cardRow.addView(btnRow, lp(14))
            }
            historyBox.addView(cardRow, lp(12))
        }
    }

    private fun openFile(uriString: String) {
        try {
            val uri = Uri.parse(uriString)
            val type = contentResolver.getType(uri) ?: "*/*"
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, type)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (e: Exception) {
            toast("ফাইলটা খোলা গেল না — Downloads ফোল্ডারে দেখো")
        }
    }
}
