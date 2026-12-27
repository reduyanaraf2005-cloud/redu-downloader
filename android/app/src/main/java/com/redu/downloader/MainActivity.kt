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
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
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
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * NewPipeExtractor-এর জন্য OkHttp downloader।
 * v1.2 ঠিক: extractor নিজে যে User-Agent/header দেয় (যেমন VISIONOS client-এর
 * UA) সেটাই হুবহু পাঠানো হয় — আগে Chrome-এর UA আগে বসিয়ে তার উপর extractor-এর
 * UA যোগ করা হতো, ফলে দুটো UA যেত আর client-এর সঙ্গে UA মিলত না (403-এর এক কারণ)।
 */
class OkDownloader : Downloader() {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    override fun execute(request: org.schabi.newpipe.extractor.downloader.Request): Response {
        val builder = Request.Builder().url(request.url())
        var hasUa = false
        request.headers().forEach { (name, values) ->
            if (name.equals("User-Agent", ignoreCase = true)) hasUa = true
            values.forEach { builder.addHeader(name, it) }
        }
        if (!hasUa) builder.header("User-Agent", UA)
        val data = request.dataToSend()
        when (request.httpMethod()) {
            "POST" -> builder.post((data ?: ByteArray(0)).toRequestBody(
                "application/json".toMediaTypeOrNull()))
            "HEAD" -> builder.head()
            else -> builder.get()
        }
        client.newCall(builder.build()).execute().use { resp ->
            return Response(resp.code, resp.message, resp.headers.toMultimap(),
                resp.body?.string() ?: "", resp.request.url.toString())
        }
    }

    companion object {
        const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    }
}

/** stream URL কোন client থেকে এসেছে (URL-এর c= অংশ) সেই client-এর UA। */
object StreamUa {
    const val WEB = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    const val IOS = "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X; en_US)"
    const val ANDROID = "com.google.android.youtube/19.45.38 (Linux; U; Android 14; en_US) gzip"
    const val ANDROID_VR = "com.google.android.apps.youtube.vr.oculus/1.60.19 " +
        "(Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
    const val TV = "Mozilla/5.0 (SMART-TV; Linux; Tizen 6.5) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) 85.0.4183.93/6.5 TV Safari/537.36"

    fun visionOs(): String = try {
        YoutubeParsingHelper.getVisionOsUserAgent(Localization.DEFAULT)
    } catch (e: Exception) {
        "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; GB)"
    }

    fun forUrl(url: String): String {
        val c = Regex("""[?&]c=([A-Z_]+)""").find(url)?.groupValues?.get(1) ?: ""
        return when (c) {
            "VISIONOS" -> visionOs()
            "IOS" -> IOS
            "ANDROID" -> ANDROID
            "ANDROID_VR" -> ANDROID_VR
            "TVHTML5", "TVHTML5_SIMPLY_EMBEDDED_PLAYER" -> TV
            "WEB", "WEB_EMBEDDED_PLAYER", "WEB_REMIX", "MWEB" -> WEB
            else -> if (url.contains("googlevideo.com")) visionOs() else OkDownloader.UA
        }
    }

    /** 403 হলে একে একে চেষ্টা করার UA তালিকা (মিলিয়ে-টা সবার আগে)। */
    fun rotation(url: String): List<String> =
        (listOf(forUrl(url), visionOs(), IOS, ANDROID_VR, WEB, ANDROID, TV)).distinct()
}

class HttpError(val code: Int) : Exception("HTTP $code")

class MainActivity : Activity() {

    // ছবির রং: গাঢ় সবুজ + সোনালি
    private val bg = Color.parseColor("#04120B")
    private val bgTop = Color.parseColor("#0B2B19")
    private val card = Color.parseColor("#0A2013")
    private val card2 = Color.parseColor("#0E2A19")
    private val inputBg = Color.parseColor("#06180E")
    private val gold = Color.parseColor("#E8C15A")
    private val goldBorder = Color.parseColor("#8A6D2F")
    private val green = Color.parseColor("#2FBF71")
    private val greenDark = Color.parseColor("#0B6B34")
    private val darkOnGold = Color.parseColor("#241A02")
    private val muted = Color.parseColor("#9DB8A8")
    private val border = Color.parseColor("#1E4A2E")

    private val executor = Executors.newCachedThreadPool()
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    // পর্দা
    private var tab = 0 // 0 হোম 1 ডাউনলোড 2 ইতিহাস 3 সেটিংস
    private lateinit var screens: List<ScrollView>
    private lateinit var navItems: List<LinearLayout>

    // হোমের অংশ
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var resultCard: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var metaView: TextView
    private lateinit var thumb: ImageView
    private lateinit var searchBox: LinearLayout
    private lateinit var qualityBox: LinearLayout
    private lateinit var audioBox: LinearLayout
    private lateinit var recentBox: LinearLayout
    private lateinit var progressCard: LinearLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var progressText: TextView
    private lateinit var cancelBtn: Button

    // ডাউনলোড পর্দা
    private lateinit var dlProgressText: TextView
    private lateinit var dlProgressBar: ProgressBar
    private lateinit var dlListBox: LinearLayout
    private lateinit var historyBox: LinearLayout
    private lateinit var settingsBox: LinearLayout

    @Volatile private var currentCall: Call? = null
    @Volatile private var cancelled = false
    @Volatile private var downloading = false
    @Volatile private var fetching = false
    private var currentSourceUrl: String = ""
    private var currentInfo: StreamInfo? = null
    private var currentInfoUrl: String = ""
    private var pendingDirect: Triple<String, String, String?>? = null // url, fileName, mime
    private var lastProgressLabel: String = ""
    private var lastProgressPct: Int = -1

    private val prefs get() = getSharedPreferences("settings", Context.MODE_PRIVATE)
    private var selectedHeight: Int
        get() = prefs.getInt("quality", 1080)
        set(v) = prefs.edit().putInt("quality", v).apply()
    private var audioKbps: Int
        get() = prefs.getInt("audioKbps", 320)
        set(v) = prefs.edit().putInt("audioKbps", v).apply()
    private var saveFolder: String
        get() = prefs.getString("folder", "REDU Downloader") ?: "REDU Downloader"
        set(v) = prefs.edit().putString("folder", v).apply()
    private var keepHistory: Boolean
        get() = prefs.getBoolean("keepHistory", true)
        set(v) = prefs.edit().putBoolean("keepHistory", v).apply()
    private val langEn: Boolean get() = prefs.getString("lang", "bn") == "en"
    private fun t(bn: String, en: String) = if (langEn) en else bn

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NewPipe.init(OkDownloader())
        buildUi()
        handleIntent(intent)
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
                switchTab(0)
                fetchInfo(url, Auto.NONE)
            }
        }
    }

    private fun extractUrl(text: String): String? =
        Regex("""https?://\S+""").find(text)?.value?.trimEnd(')', ']', '"', '\'')

    private enum class Auto { NONE, VIDEO, AUDIO }

    // ---------- UI সাহায্য ----------
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radiusDp: Float = 14f, stroke: Int = 0, strokeDp: Int = 1): GradientDrawable =
        GradientDrawable().apply {
            setColor(color); cornerRadius = dp(radiusDp.toInt()).toFloat()
            if (stroke != 0) setStroke(dp(strokeDp), stroke)
        }

    private fun gradient(c1: Int, c2: Int, radiusDp: Float = 16f): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(c1, c2))
            .apply { cornerRadius = dp(radiusDp.toInt()).toFloat() }

    private fun text(s: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = s; textSize = size; setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun lp(topDp: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(topDp) }

    private fun bn(n: Int): String = if (langEn) n.toString() else n.toString().map { c ->
        if (c.isDigit()) "০১২৩৪৫৬৭৮৯"[c - '0'] else c
    }.joinToString("")

    private fun durationText(sec: Long): String {
        if (sec <= 0) return ""
        val h = sec / 3600; val m = (sec % 3600) / 60; val s = sec % 60
        fun p(v: Long) = v.toString().padStart(2, '0').map {
            if (langEn) it else "০১২৩৪৫৬৭৮৯"[it - '0']
        }.joinToString("")
        return if (h > 0) "${bn(h.toInt())}:${p(m)}:${p(s)}" else "${bn(m.toInt())}:${p(s)}"
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun setStatus(s: String) = runOnUiThread { status.text = s }

    // ---------- পুরো পর্দা ----------
    private fun buildUi(keepInput: String = "", keepTab: Int = 0) {
        window.statusBarColor = bg
        window.navigationBarColor = Color.parseColor("#062015")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(bgTop, bg, bg))
        }
        val frame = FrameLayout(this)
        val home = scrollScreen { buildHome(it) }
        val downloads = scrollScreen { buildDownloads(it) }
        val history = scrollScreen { buildHistory(it) }
        val settings = scrollScreen { buildSettings(it) }
        screens = listOf(home, downloads, history, settings)
        screens.forEach { frame.addView(it, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
        root.addView(frame, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(buildNav())
        setContentView(root)

        if (keepInput.isNotBlank()) input.setText(keepInput)
        refreshQualityCards()
        refreshAudioCard()
        refreshRecent()
        refreshDownloads()
        refreshHistory()
        refreshSettings()
        updateProgressUi()
        switchTab(keepTab)
    }

    private fun scrollScreen(build: (LinearLayout) -> Unit): ScrollView {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), dp(24))
        }
        build(col)
        return ScrollView(this).apply { isFillViewport = true; addView(col) }
    }

    private fun switchTab(i: Int) {
        tab = i
        screens.forEachIndexed { idx, s -> s.visibility = if (idx == i) View.VISIBLE else View.GONE }
        navItems.forEachIndexed { idx, item ->
            val icon = item.getChildAt(0) as TextView
            val label = item.getChildAt(1) as TextView
            val dot = item.getChildAt(2)
            val c = if (idx == i) gold else muted
            icon.setTextColor(c); label.setTextColor(c)
            label.typeface = if (idx == i) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            dot.visibility = if (idx == i) View.VISIBLE else View.INVISIBLE
        }
        if (i == 0) refreshRecent()
        if (i == 1) refreshDownloads()
        if (i == 2) refreshHistory()
        if (i == 3) refreshSettings()
    }

    private fun buildNav(): LinearLayout {
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#0A2A18"), Color.parseColor("#051A0F"))).apply {
                cornerRadii = floatArrayOf(dp(22).toFloat(), dp(22).toFloat(),
                    dp(22).toFloat(), dp(22).toFloat(), 0f, 0f, 0f, 0f)
                setStroke(dp(1), goldBorder)
            }
            setPadding(dp(8), dp(8), dp(8), dp(10))
        }
        val items = listOf(
            "⌂" to t("হোম", "Home"),
            "⬇" to t("ডাউনলোড", "Downloads"),
            "◷" to t("ইতিহাস", "History"),
            "⚙" to t("সেটিংস", "Settings")
        )
        navItems = items.mapIndexed { idx, (icon, label) ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                setPadding(0, dp(2), 0, dp(2))
                setOnClickListener { switchTab(idx) }
            }
            item.addView(text(icon, 22f, muted, true).apply { gravity = Gravity.CENTER })
            item.addView(text(label, 12f, muted).apply { gravity = Gravity.CENTER })
            item.addView(View(this).apply {
                background = rounded(gold, 3f)
            }, LinearLayout.LayoutParams(dp(5), dp(5)).apply {
                topMargin = dp(3); gravity = Gravity.CENTER_HORIZONTAL
            })
            nav.addView(item, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            item
        }
        return nav
    }

    private fun circleBtn(label: String, sizeDp: Int, fg: Int, bgColor: Int,
                          stroke: Int = goldBorder, textSize: Float = 17f): TextView =
        text(label, textSize, fg, true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(bgColor)
                if (stroke != 0) setStroke(dp(1), stroke)
            }
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
            isClickable = true
        }

    private fun pill(label: String, fg: Int, bgColor: Int = Color.parseColor("#0A1F13"),
                     stroke: Int = goldBorder, size: Float = 11f): TextView =
        text(label, size, fg, true).apply {
            background = rounded(bgColor, 20f, stroke)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            gravity = Gravity.CENTER
        }

    // ---------- হোম ----------
    private fun buildHome(root: LinearLayout) {
        // হেডার: লোগো + নাম + ঘণ্টা + মেনু (ছবির মতো)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(ImageView(this).apply { setImageResource(R.mipmap.ic_launcher) },
            LinearLayout.LayoutParams(dp(50), dp(50)))
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0)
        }
        val appTitle = text("", 21f, Color.WHITE, true)
        appTitle.text = android.text.SpannableString("REDU Downloader").apply {
            setSpan(android.text.style.ForegroundColorSpan(gold), 5, length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        titles.addView(appTitle)
        titles.addView(text(t("ভিডিও ও গান দ্রুত ডাউনলোড করুন", "Download video & music fast"),
            13.5f, Color.parseColor("#7FD6A4"), true))
        titles.addView(text("Fast • Safe • HD Quality", 11.5f, muted))
        header.addView(titles, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        val bellWrap = FrameLayout(this)
        val bell = circleBtn("🔔", 40, gold, Color.parseColor("#0A2013"))
        bell.setOnClickListener {
            switchTab(1)
            toast(if (downloading) t("ডাউনলোড চলছে", "Download running")
                  else t("নতুন খবর নেই — ডাউনলোড এখানে দেখবে", "No news — downloads show here"))
        }
        bellWrap.addView(bell)
        bellWrap.addView(View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(Color.parseColor("#E5484D"))
            }
        }, FrameLayout.LayoutParams(dp(9), dp(9), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(4); rightMargin = dp(5)
        })
        header.addView(bellWrap)
        val menu = circleBtn("⋮", 40, gold, Color.parseColor("#0A2013"), textSize = 20f)
        menu.setOnClickListener { switchTab(3) }
        header.addView(menu, LinearLayout.LayoutParams(dp(40), dp(40)).apply { leftMargin = dp(10) })
        root.addView(header)

        // লিংক কার্ড
        val linkCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.parseColor("#081A10"), 18f, goldBorder)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val linkHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        linkHead.addView(circleBtn("🔗", 34, gold, Color.parseColor("#0A2013"), textSize = 15f))
        linkHead.addView(text(t("লিংক পেস্ট করুন", "Paste link"), 17f, Color.WHITE, true).apply {
            setPadding(dp(10), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        linkHead.addView(pill("● YouTube • Facebook • TikTok", Color.parseColor("#E8D9A8"), size = 10f))
        linkCard.addView(linkHead)

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = rounded(inputBg, 14f, border)
            setPadding(dp(12), dp(6), dp(8), dp(6))
        }
        inputRow.addView(text("🔗", 15f, muted))
        input = EditText(this).apply {
            hint = t("এখানে আপনার লিংক পেস্ট করুন…\nhttps://youtu.be/…",
                     "Paste your link here…\nhttps://youtu.be/…")
            setHintTextColor(muted); setTextColor(Color.WHITE); textSize = 15f
            inputType = InputType.TYPE_CLASS_TEXT
            background = null
            setPadding(dp(10), dp(8), dp(6), dp(8))
            setSingleLine(false); maxLines = 3
        }
        inputRow.addView(input, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val clearX = circleBtn("✕", 28, muted, Color.parseColor("#14301E"), stroke = 0, textSize = 13f)
        clearX.setOnClickListener { input.setText("") }
        inputRow.addView(clearX)
        linkCard.addView(inputRow, lp(12))

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val pasteBtn = outlineBtn("📋  " + t("পেস্ট করুন", "Paste"), gold, goldBorder)
        pasteBtn.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(this)?.toString()
            val url = clip?.let { extractUrl(it) } ?: clip
            if (!url.isNullOrBlank()) { input.setText(url); toast(t("লিংক বসানো হলো", "Link pasted")) }
            else toast(t("কপি করা কিছু নেই", "Nothing copied"))
        }
        val clearBtn = outlineBtn("🗑  " + t("মুছুন", "Clear"), Color.WHITE, border)
        clearBtn.setOnClickListener { input.setText("") }
        row.addView(pasteBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { rightMargin = dp(10) })
        row.addView(clearBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        linkCard.addView(row, lp(12))

        linkCard.addView(text(t("সমর্থিত প্ল্যাটফর্ম", "Supported platforms"), 12f, muted), lp(14))
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val platforms = listOf(
            Triple("▶", "YouTube", "#E5484D"), Triple("f", "Facebook", "#3B82F6"),
            Triple("♪", "TikTok", "#FFFFFF"), Triple("◎", "Instagram", "#E1306C")
        )
        platforms.forEachIndexed { i, (icon, name, color) ->
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = rounded(Color.parseColor("#0A1F13"), 10f, border)
                setPadding(dp(6), dp(7), dp(6), dp(7))
                isClickable = true
                setOnClickListener {
                    toast(t("$name লিংক পেস্ট করে ডাউনলোড করুন চাপো",
                            "Paste a $name link and tap Download"))
                }
            }
            chip.addView(text(icon, 11f, Color.parseColor(color), true).apply {
                gravity = Gravity.CENTER
                background = rounded(Color.parseColor("#12291A"), 6f)
                setPadding(dp(5), dp(1), dp(5), dp(1))
            })
            chip.addView(text(name, 10.5f, Color.WHITE, true).apply { setPadding(dp(4), 0, 0, 0); maxLines = 1 })
            chips.addView(chip, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (i > 0) leftMargin = dp(7)
            })
        }
        linkCard.addView(chips, lp(8))
        root.addView(linkCard, lp(16))

        // বড় সবুজ ডাউনলোড বোতাম (ছবির মতো)
        val goBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = gradient(Color.parseColor("#22C55E"), greenDark, 16f)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            isClickable = true
            setOnClickListener { onGo() }
        }
        goBtn.addView(circleBtn("⬇", 46, Color.WHITE, Color.parseColor("#2FBF71"),
            stroke = 0, textSize = 21f))
        val goTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0)
        }
        goTexts.addView(text(t("ডাউনলোড করুন", "Download"), 21f, Color.WHITE, true))
        goTexts.addView(text("Download Video", 13f, Color.parseColor("#C9F2D8")))
        goBtn.addView(goTexts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        goBtn.addView(text("»", 26f, Color.WHITE, true))
        root.addView(goBtn, lp(14))

        status = text("", 13.5f, muted)
        root.addView(status, lp(10))

        // অগ্রগতি (ডাউনলোড চললে)
        progressCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(card, 16f, border)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            visibility = View.GONE
        }
        progressText = text("", 14.5f, gold, true)
        progressCard.addView(progressText)
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressDrawable = rounded(green, 6f)
            background = rounded(Color.parseColor("#14301E"), 6f)
        }
        progressCard.addView(progressBar, LinearLayout.LayoutParams(MATCH_PARENT, dp(12)).apply { topMargin = dp(10) })
        cancelBtn = outlineBtn("✕  " + t("বাতিল করো", "Cancel"), Color.parseColor("#F2A0A0"),
            Color.parseColor("#7A2E2E"))
        cancelBtn.setOnClickListener { cancelled = true; currentCall?.cancel() }
        progressCard.addView(cancelBtn, lp(12))
        root.addView(progressCard, lp(4))

        // ফলাফল কার্ড (থাম্বনেইল + নাম) — তথ্য এলে দেখায়
        resultCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(card, 16f, border)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            visibility = View.GONE
        }
        thumb = ImageView(this).apply {
            adjustViewBounds = true; scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE; background = rounded(card2, 12f)
        }
        resultCard.addView(thumb, LinearLayout.LayoutParams(MATCH_PARENT, dp(180)))
        titleView = text("", 16f, Color.WHITE, true)
        resultCard.addView(titleView, lp(10))
        metaView = text("", 13f, muted)
        resultCard.addView(metaView, lp(4))
        root.addView(resultCard, lp(6))

        searchBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(searchBox)

        // ভিডিও কোয়ালিটি (ছবির মতো)
        val qHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        qHead.addView(iconBox("🎬"))
        qHead.addView(text(t("ভিডিও কোয়ালিটি বেছে নিন", "Choose video quality"),
            17f, Color.WHITE, true).apply { setPadding(dp(10), 0, 0, 0) },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        qHead.addView(pill("MP4", gold))
        root.addView(qHead, lp(18))
        qualityBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(qualityBox, lp(10))

        // গান / অডিও (ছবির মতো)
        val aHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        aHead.addView(iconBox("🎵"))
        aHead.addView(text(t("গান / অডিও (MP3)", "Song / Audio (MP3)"),
            17f, Color.WHITE, true).apply { setPadding(dp(10), 0, 0, 0) },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        aHead.addView(pill("MP3 • 320kbps", green, Color.parseColor("#0A2A18"), greenDark))
        root.addView(aHead, lp(18))
        audioBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(audioBox, lp(10))

        // সাম্প্রতিক ডাউনলোড
        val rHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        rHead.addView(text(t("সাম্প্রতিক ডাউনলোড", "Recent downloads"), 17f, Color.WHITE, true),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val seeAll = text(t("সব দেখুন  ›", "See all  ›"), 13.5f, gold, true).apply {
            isClickable = true; setOnClickListener { switchTab(2) }
        }
        rHead.addView(seeAll)
        root.addView(rHead, lp(20))
        recentBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(recentBox, lp(6))
    }

    private fun iconBox(icon: String): TextView = text(icon, 16f, gold, true).apply {
        gravity = Gravity.CENTER
        background = rounded(Color.parseColor("#0E2A19"), 10f, border)
        layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
    }

    private fun outlineBtn(label: String, fg: Int, stroke: Int): Button =
        Button(this).apply {
            text = label; setTextColor(fg); textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            background = rounded(Color.parseColor("#0A1F13"), 12f, stroke)
            stateListAnimator = null
            isAllCaps = false
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }

    // ---------- মানের কার্ড ----------
    private data class QCard(val height: Int, val badge: String, val badgeBg: String,
                             val badgeFg: Int, val approxMb: Int)
    private val qCards = listOf(
        QCard(1080, "Full HD", "#E8C15A", darkOnGold, 85),
        QCard(720, "HD", "#1DB954", Color.WHITE, 45),
        QCard(480, "SD", "#2A3B30", muted, 22),
        QCard(360, "Low", "#2A3B30", muted, 12)
    )

    private fun availableHeights(): Set<Int>? {
        val info = currentInfo ?: return null
        return (info.videoStreams + info.videoOnlyStreams)
            .filter { it.content.isNotBlank() && it.isUrl }
            .map { it.height }.toSet()
    }

    private fun estimatedMb(height: Int): Long? {
        val info = currentInfo ?: return null
        val v = pickVideoStream(info, height) ?: return null
        val a = pickAudioStream(info, forMux = true)
        val bps = v.bitrate.toLong() + (if (v.isVideoOnly) (a?.averageBitrate ?: 128) * 1000L else 0L)
        if (bps <= 0 || info.duration <= 0) return null
        return bps * info.duration / 8 / 1_000_000
    }

    private fun refreshQualityCards() {
        if (!::qualityBox.isInitialized) return
        qualityBox.removeAllViews()
        val avail = availableHeights()
        qCards.chunked(2).forEach { pair ->
            val rowL = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { i, q ->
                val selected = selectedHeight == q.height
                val unavailable = avail != null && q.height !in avail
                val cardL = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = rounded(
                        if (selected) Color.parseColor("#12291A") else card, 14f,
                        if (selected) gold else border, if (selected) 2 else 1)
                    setPadding(dp(11), dp(12), dp(11), dp(12))
                    alpha = if (unavailable) 0.45f else 1f
                    isClickable = true
                    setOnClickListener {
                        if (unavailable) {
                            toast(t("এই ভিডিওতে ${bn(q.height)}p নেই", "${q.height}p not available"))
                        } else {
                            selectedHeight = q.height
                            refreshQualityCards()
                        }
                    }
                }
                val top = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                }
                top.addView(text("${bn(q.height)}p", 20f, Color.WHITE, true))
                top.addView(pill(q.badge, q.badgeFg, Color.parseColor(q.badgeBg), stroke = 0, size = 9.5f)
                    .apply { layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                        .apply { leftMargin = dp(8) } })
                top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
                top.addView(if (selected)
                    circleBtn("✓", 21, darkOnGold, gold, stroke = 0, textSize = 14f)
                else
                    circleBtn("", 21, muted, Color.TRANSPARENT, stroke = muted, textSize = 14f))
                cardL.addView(top)
                val bottom = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                }
                val est = estimatedMb(q.height)
                val sizeText = when {
                    unavailable -> t("MP4 • নেই", "MP4 • N/A")
                    est != null -> "MP4 • ~${bn(est.toInt())} MB"
                    else -> "MP4 • ~${bn(q.approxMb)} MB"
                }
                bottom.addView(text("🎞  $sizeText", 12.5f, muted),
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                bottom.addView(text("🎬", 17f, if (selected) gold else muted))
                cardL.addView(bottom, lp(8))
                rowL.addView(cardL, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    if (i > 0) leftMargin = dp(10)
                })
            }
            qualityBox.addView(rowL, lp(if (qualityBox.childCount == 0) 0 else 10))
        }
    }

    private fun refreshAudioCard() {
        if (!::audioBox.isInitialized) return
        audioBox.removeAllViews()
        val cardL = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = rounded(card, 14f, border)
            setPadding(dp(14), dp(12), dp(12), dp(12))
            isClickable = true
            setOnClickListener { onAudioTap() }
        }
        cardL.addView(circleBtn("🎵", 42, Color.WHITE, greenDark, stroke = gold, textSize = 19f))
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0)
        }
        col.addView(text(t("MP3 গান ডাউনলোড", "MP3 song download"), 14f, Color.WHITE, true).apply { maxLines = 1 })
        col.addView(text("High Quality • 192 - 320 kbps", 11f, muted).apply { maxLines = 1 })
        cardL.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        listOf(320, 128).forEach { kbps ->
            val sel = audioKbps == kbps
            val p = pill("${bn(kbps)} kbps", if (sel) darkOnGold else Color.WHITE,
                if (sel) gold else Color.parseColor("#0A1F13"),
                if (sel) 0 else goldBorder, size = 10.5f)
            p.isClickable = true
            p.setOnClickListener { audioKbps = kbps; refreshAudioCard() }
            cardL.addView(p, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                .apply { leftMargin = dp(7) })
        }
        cardL.addView(text("  ›", 20f, muted, true))
        audioBox.addView(cardL)
    }

    // ---------- ডাউনলোড / ইতিহাস / সেটিংস পর্দা ----------
    private fun screenTitle(root: LinearLayout, title: String, sub: String) {
        root.addView(text(title, 23f, Color.WHITE, true))
        root.addView(text(sub, 13f, muted), lp(4))
    }

    private fun buildDownloads(root: LinearLayout) {
        screenTitle(root, t("ডাউনলোড", "Downloads"),
            t("চলমান ও শেষ হওয়া ডাউনলোড", "Running and finished downloads"))
        val cardL = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(card, 16f, border)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        dlProgressText = text(t("এখন কিছু নামছে না।", "Nothing downloading now."), 14.5f, gold, true)
        cardL.addView(dlProgressText)
        dlProgressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressDrawable = rounded(green, 6f)
            background = rounded(Color.parseColor("#14301E"), 6f)
        }
        cardL.addView(dlProgressBar, LinearLayout.LayoutParams(MATCH_PARENT, dp(12)).apply { topMargin = dp(10) })
        val cancel2 = outlineBtn("✕  " + t("বাতিল করো", "Cancel"),
            Color.parseColor("#F2A0A0"), Color.parseColor("#7A2E2E"))
        cancel2.setOnClickListener { cancelled = true; currentCall?.cancel() }
        cardL.addView(cancel2, lp(12))
        root.addView(cardL, lp(16))
        root.addView(text(t("শেষ ডাউনলোড", "Finished"), 17f, Color.WHITE, true), lp(20))
        dlListBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(dlListBox, lp(6))
    }

    private fun buildHistory(root: LinearLayout) {
        screenTitle(root, t("ইতিহাস", "History"),
            t("আগের সব ডাউনলোড — খোলো বা আবার নামাও", "All past downloads — open or re-download"))
        val clearAll = outlineBtn("🗑  " + t("ইতিহাস সব মুছুন", "Clear all history"),
            Color.parseColor("#F2A0A0"), Color.parseColor("#7A2E2E"))
        clearAll.setOnClickListener {
            getSharedPreferences("history", Context.MODE_PRIVATE).edit().clear().apply()
            refreshHistory(); refreshRecent(); refreshDownloads()
            toast(t("ইতিহাস মোছা হলো", "History cleared"))
        }
        root.addView(clearAll, lp(14))
        historyBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(historyBox, lp(8))
    }

    private fun buildSettings(root: LinearLayout) {
        screenTitle(root, t("সেটিংস", "Settings"), "REDU Downloader v1.2")
        settingsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(settingsBox, lp(8))
    }

    private fun settingsSection(title: String): LinearLayout {
        val sec = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(card, 16f, border)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        sec.addView(text(title, 16f, Color.WHITE, true))
        return sec
    }

    private fun optionRow(options: List<Pair<String, Boolean>>, onPick: (Int) -> Unit): LinearLayout {
        val rowL = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        options.forEachIndexed { i, (label, sel) ->
            val p = pill(label, if (sel) darkOnGold else Color.WHITE,
                if (sel) gold else Color.parseColor("#0A1F13"),
                if (sel) 0 else goldBorder, size = 12.5f)
            p.setPadding(dp(11), dp(8), dp(11), dp(8))
            p.isClickable = true
            p.setOnClickListener { onPick(i) }
            rowL.addView(p, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                if (i > 0) leftMargin = dp(8)
            })
        }
        return rowL
    }

    private fun refreshSettings() {
        if (!::settingsBox.isInitialized) return
        settingsBox.removeAllViews()

        val qSec = settingsSection(t("পছন্দের ভিডিও মান", "Preferred video quality"))
        qSec.addView(text(t("ডাউনলোড বোতাম এই মানেই নামাবে (না থাকলে কাছের মান)।",
            "Download button uses this quality (nearest if unavailable)."), 12.5f, muted), lp(4))
        qSec.addView(optionRow(qCards.map { "${bn(it.height)}p" to (selectedHeight == it.height) }) { i ->
            selectedHeight = qCards[i].height; refreshSettings(); refreshQualityCards()
        }, lp(12))
        settingsBox.addView(qSec, lp(12))

        val aSec = settingsSection(t("গানের মান", "Audio quality"))
        aSec.addView(text(t("YouTube-এ আসল অডিও সাধারণত সর্বোচ্চ ১২৮–১৬০ kbps (m4a) থাকে; " +
            "৩২০ বাছলে সেরাটাই নামবে। ফাইল আসল format-এই থাকে, MP3-তে বদলানো হয় না।",
            "YouTube audio is usually max 128–160 kbps (m4a); 320 picks the best. " +
            "File keeps its real format, not converted to MP3."), 12.5f, muted), lp(4))
        aSec.addView(optionRow(listOf("${bn(320)} kbps" to (audioKbps == 320),
            "${bn(128)} kbps" to (audioKbps == 128))) { i ->
            audioKbps = if (i == 0) 320 else 128; refreshSettings(); refreshAudioCard()
        }, lp(12))
        settingsBox.addView(aSec, lp(12))

        val fSec = settingsSection(t("সেভ ফোল্ডার", "Save folder"))
        fSec.addView(optionRow(listOf(
            "Downloads/REDU Downloader" to (saveFolder == "REDU Downloader"),
            "Downloads" to (saveFolder.isEmpty()))) { i ->
            saveFolder = if (i == 0) "REDU Downloader" else ""; refreshSettings()
        }, lp(12))
        settingsBox.addView(fSec, lp(12))

        val lSec = settingsSection(t("ভাষা / Language", "Language / ভাষা"))
        lSec.addView(optionRow(listOf("বাংলা" to !langEn, "English" to langEn)) { i ->
            prefs.edit().putString("lang", if (i == 0) "bn" else "en").apply()
            buildUi(input.text.toString(), 3)
        }, lp(12))
        settingsBox.addView(lSec, lp(12))

        val hSec = settingsSection(t("ইতিহাস", "History"))
        hSec.addView(optionRow(listOf(t("রাখো", "Keep") to keepHistory,
            t("রেখো না", "Don't keep") to !keepHistory)) { i ->
            keepHistory = i == 0; refreshSettings()
        }, lp(12))
        val clearBtn = outlineBtn("🗑  " + t("ইতিহাস মুছুন", "Clear history"),
            Color.parseColor("#F2A0A0"), Color.parseColor("#7A2E2E"))
        clearBtn.setOnClickListener {
            getSharedPreferences("history", Context.MODE_PRIVATE).edit().clear().apply()
            refreshHistory(); refreshRecent(); refreshDownloads()
            toast(t("ইতিহাস মোছা হলো", "History cleared"))
        }
        hSec.addView(clearBtn, lp(12))
        settingsBox.addView(hSec, lp(12))

        val about = settingsSection(t("সম্পর্কে ও সৎ সীমা", "About & honest limits"))
        about.addView(text(
            t("REDU Downloader v1.2 — YouTube আর সরাসরি ফাইল সবচেয়ে ভালো চলে। " +
              "Facebook/TikTok/Instagram পাবলিক ভিডিও হলে কখনো চলে, প্রাইভেট/লগইন লাগলে চলবে না। " +
              "YouTube মাঝে মাঝে বাধা (403) দিতে পারে — অ্যাপ নিজে অন্য পথে আবার চেষ্টা করে। " +
              "প্রাইভেট ভিডিও নামানো যায় না। নিজের বা অনুমতি আছে এমন কনটেন্টই নামাও।",
              "REDU Downloader v1.2 — YouTube and direct files work best. " +
              "Facebook/TikTok/Instagram sometimes work for public videos, not private/login ones. " +
              "YouTube may sometimes block (403) — the app retries another way. " +
              "Private videos cannot be downloaded. Only download content you own or may use."),
            13f, muted), lp(6))
        settingsBox.addView(about, lp(12))
    }

    // ---------- ইতিহাস তালিকা ----------
    // নাম | উৎস | Uri | থাম্বনেইল | meta | সময়
    private data class Hist(val name: String, val source: String, val uri: String,
                            val thumb: String, val meta: String)

    private fun historyItems(): List<Hist> =
        (getSharedPreferences("history", Context.MODE_PRIVATE).getString("items", "") ?: "")
            .split("\n").filter { it.isNotBlank() }.map { line ->
                val p = line.split("|")
                Hist(p.getOrNull(0) ?: line, p.getOrNull(1) ?: "", p.getOrNull(2) ?: "",
                    p.getOrNull(3) ?: "", p.getOrNull(4) ?: "")
            }

    private fun saveHistory(name: String, source: String, uri: String, thumbUrl: String, meta: String) {
        if (!keepHistory) return
        val old = historyItems()
        val entry = listOf(name.replace("|", " "), source, uri, thumbUrl, meta,
            System.currentTimeMillis().toString()).joinToString("|")
        val items = (listOf(entry) + old.map {
            listOf(it.name, it.source, it.uri, it.thumb, it.meta, "").joinToString("|")
        }).distinctBy { it.substringBefore("|") }.take(50)
        getSharedPreferences("history", Context.MODE_PRIVATE).edit()
            .putString("items", items.joinToString("\n")).apply()
    }

    private fun deleteHistoryItem(name: String) {
        val items = historyItems().filter { it.name != name }.map {
            listOf(it.name, it.source, it.uri, it.thumb, it.meta, "").joinToString("|")
        }
        getSharedPreferences("history", Context.MODE_PRIVATE).edit()
            .putString("items", items.joinToString("\n")).apply()
        refreshHistory(); refreshRecent(); refreshDownloads()
    }

    private fun historyRow(h: Hist, detailed: Boolean): LinearLayout {
        val rowL = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(card, 14f, border)
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        val imgWrap = FrameLayout(this)
        val img = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(card2, 10f)
        }
        imgWrap.addView(img, FrameLayout.LayoutParams(dp(92), dp(56)))
        imgWrap.addView(text("▶", 13f, Color.WHITE, true).apply {
            setPadding(dp(6), dp(2), dp(6), dp(2))
            background = rounded(Color.parseColor("#66000000"), 6f)
        }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.START)
            .apply { leftMargin = dp(5); bottomMargin = dp(5) })
        top.addView(imgWrap)
        if (h.thumb.isNotBlank()) loadInto(img, h.thumb)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0)
        }
        col.addView(text(h.name, 14.5f, Color.WHITE, true).apply { maxLines = 2 })
        if (h.meta.isNotBlank()) col.addView(text(h.meta, 12.5f, muted), lp(3))
        top.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        top.addView(circleBtn("✓", 28, green, Color.TRANSPARENT, stroke = green, textSize = 15f))
        rowL.addView(top)
        if (detailed) {
            val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            if (h.uri.isNotBlank()) {
                val open = outlineBtn("▶  " + t("খোলো", "Open"), green, greenDark)
                open.setOnClickListener { openFile(h.uri) }
                btnRow.addView(open, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                    .apply { rightMargin = dp(8) })
            }
            if (h.source.isNotBlank()) {
                val again = outlineBtn("↻  " + t("আবার নামাও", "Again"), Color.WHITE, border)
                again.setOnClickListener {
                    switchTab(0); input.setText(h.source); onGo()
                }
                btnRow.addView(again, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                    .apply { rightMargin = dp(8) })
            }
            val del = outlineBtn("🗑", Color.parseColor("#F2A0A0"), Color.parseColor("#7A2E2E"))
            del.setOnClickListener { deleteHistoryItem(h.name) }
            btnRow.addView(del, LinearLayout.LayoutParams(0, WRAP_CONTENT, 0.5f))
            rowL.addView(btnRow, lp(10))
        } else {
            rowL.isClickable = true
            rowL.setOnClickListener { if (h.uri.isNotBlank()) openFile(h.uri) else switchTab(2) }
        }
        return rowL
    }

    private fun refreshRecent() {
        if (!::recentBox.isInitialized) return
        recentBox.removeAllViews()
        val items = historyItems().take(3)
        if (items.isEmpty()) {
            recentBox.addView(text(t("এখনো কিছু নামানো হয়নি। লিংক পেস্ট করে ডাউনলোড করুন চাপো।",
                "Nothing downloaded yet. Paste a link and tap Download."), 13.5f, muted), lp(4))
            return
        }
        items.forEach { recentBox.addView(historyRow(it, detailed = false), lp(10)) }
    }

    private fun refreshDownloads() {
        if (!::dlListBox.isInitialized) return
        dlListBox.removeAllViews()
        val items = historyItems()
        if (items.isEmpty()) {
            dlListBox.addView(text(t("শেষ হওয়া ডাউনলোড এখানে দেখাবে।",
                "Finished downloads will show here."), 13.5f, muted), lp(4))
        } else {
            items.forEach { dlListBox.addView(historyRow(it, detailed = true), lp(10)) }
        }
        updateProgressUi()
    }

    private fun refreshHistory() {
        if (!::historyBox.isInitialized) return
        historyBox.removeAllViews()
        val items = historyItems()
        if (items.isEmpty()) {
            historyBox.addView(text(t("ইতিহাস খালি।", "History is empty."), 13.5f, muted), lp(4))
        } else {
            items.forEach { historyBox.addView(historyRow(it, detailed = true), lp(10)) }
        }
    }

    private fun openFile(uriString: String) {
        try {
            val uri = Uri.parse(uriString)
            val type = contentResolver.getType(uri) ?: "*/*"
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, type)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (e: Exception) {
            toast(t("ফাইলটা খোলা গেল না — Downloads ফোল্ডারে দেখো",
                "Could not open — check Downloads folder"))
        }
    }

    private fun loadInto(img: ImageView, url: String) {
        img.tag = url
        executor.execute {
            try {
                http.newCall(Request.Builder().url(url)
                    .header("User-Agent", OkDownloader.UA).build()).execute().use { resp ->
                    val bytes = resp.body?.bytes() ?: return@use
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    runOnUiThread { if (img.tag == url && bmp != null) img.setImageBitmap(bmp) }
                }
            } catch (_: Exception) { }
        }
    }

    private fun sanitize(name: String): String =
        name.replace(Regex("""[\\/:*?"<>|]"""), " ").trim().take(80).ifBlank { "REDU Download" }

    // ---------- খোঁজা ও তথ্য আনা ----------
    private fun onGo() {
        val raw = input.text.toString().trim()
        if (raw.isBlank()) { toast(t("আগে লিংক বা নাম লেখো", "Write a link or name first")); return }
        val url = extractUrl(raw)
        if (url == null) { searchYouTube(raw); return }
        if (downloading) { toast(t("একটা ডাউনলোড চলছে — আগে শেষ হোক বা বাতিল করো",
            "A download is running — wait or cancel")); return }
        when {
            pendingDirect != null && url == currentSourceUrl -> {
                val (u, name, mime) = pendingDirect!!
                downloadSingle(u, name, mime, metaLabel = t("ফাইল", "File"), thumbUrl = "")
            }
            currentInfo != null && url == currentInfoUrl -> downloadSelectedVideo()
            else -> fetchInfo(url, Auto.VIDEO)
        }
    }

    private fun onAudioTap() {
        val raw = input.text.toString().trim()
        val url = extractUrl(raw)
        if (downloading) { toast(t("একটা ডাউনলোড চলছে", "A download is running")); return }
        when {
            currentInfo != null && (url == null || url == currentInfoUrl) -> downloadAudio()
            url != null -> fetchInfo(url, Auto.AUDIO)
            else -> toast(t("আগে গানের লিংক পেস্ট করো", "Paste a song link first"))
        }
    }

    private fun searchYouTube(query: String) {
        resultCard.visibility = View.GONE
        searchBox.removeAllViews()
        setStatus("🔍 " + t("খোঁজা হচ্ছে: $query …", "Searching: $query …"))
        executor.execute {
            try {
                val handler = ServiceList.YouTube.searchQHFactory.fromQuery(query)
                val info = SearchInfo.getInfo(ServiceList.YouTube, handler)
                val items = info.relatedItems.filterIsInstance<StreamInfoItem>().take(15)
                runOnUiThread {
                    if (items.isEmpty()) setStatus(t("কিছু পাওয়া গেল না। অন্য নাম লিখে দেখো।",
                        "Nothing found. Try another name."))
                    else {
                        setStatus(t("একটাতে চাপ দাও 👇", "Tap one 👇"))
                        items.forEach { item -> addSearchRow(item) }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    setStatus(t("খোঁজা গেল না। ইন্টারনেট দেখো, আবার চেষ্টা করো।",
                        "Search failed. Check internet and retry.") + " (${e.javaClass.simpleName})")
                }
            }
        }
    }

    private fun addSearchRow(item: StreamInfoItem) {
        val rowL = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(card, 14f, border)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            isClickable = true
            setOnClickListener {
                input.setText(item.url)
                searchBox.removeAllViews()
                fetchInfo(item.url, Auto.NONE)
            }
        }
        val img = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(card2, 10f)
        }
        rowL.addView(img, LinearLayout.LayoutParams(dp(110), dp(62)))
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0)
        }
        col.addView(text(item.name, 14.5f, Color.WHITE, true).apply { maxLines = 2 })
        val meta = listOfNotNull(
            item.uploaderName?.takeIf { it.isNotBlank() },
            durationText(item.duration).takeIf { it.isNotBlank() }?.let { "⏱ $it" }
        ).joinToString("  •  ")
        if (meta.isNotBlank()) col.addView(text(meta, 12.5f, muted), lp(4))
        rowL.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        searchBox.addView(rowL, lp(10))
        item.thumbnails.maxByOrNull { it.width }?.url?.let { loadInto(img, it) }
    }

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

    private fun fetchInfo(url: String, auto: Auto) {
        if (fetching) return
        fetching = true
        currentSourceUrl = url
        currentInfo = null; currentInfoUrl = ""; pendingDirect = null
        searchBox.removeAllViews()
        titleView.text = ""; metaView.text = ""
        thumb.visibility = View.GONE
        resultCard.visibility = View.GONE
        refreshQualityCards()

        if (isDirectFile(url)) {
            fetching = false
            val name = Uri.parse(url).lastPathSegment ?: "file"
            pendingDirect = Triple(url, name, null)
            resultCard.visibility = View.VISIBLE
            titleView.text = name
            metaView.text = t("সরাসরি ফাইলের লিংক", "Direct file link")
            if (auto != Auto.NONE) downloadSingle(url, name, null, t("ফাইল", "File"), "")
            else setStatus(t("নামাতে ডাউনলোড করুন চাপো", "Tap Download to save"))
            return
        }
        setStatus(t("তথ্য আনা হচ্ছে… একটু অপেক্ষা করো", "Fetching info… please wait"))
        executor.execute {
            try {
                val info = StreamInfo.getInfo(url)
                fetching = false
                runOnUiThread {
                    currentInfo = info; currentInfoUrl = url
                    showInfo(info)
                    when (auto) {
                        Auto.VIDEO -> downloadSelectedVideo()
                        Auto.AUDIO -> downloadAudio()
                        Auto.NONE -> setStatus(t("মান বেছে ডাউনলোড করুন চাপো, অথবা গানের কার্ডে চাপ দাও",
                            "Pick quality and tap Download, or tap the song card"))
                    }
                }
            } catch (e: Exception) {
                fetching = false
                if (isSocial(url)) trySocial(url, auto)
                else runOnUiThread {
                    setStatus(t("এই লিংক থেকে তথ্য আনা গেল না। লিংক ঠিক আছে কিনা দেখো।",
                        "Could not fetch this link. Check it is correct.") +
                        " (${e.javaClass.simpleName})")
                }
            }
        }
    }

    private fun showInfo(info: StreamInfo) {
        setStatus("")
        resultCard.visibility = View.VISIBLE
        titleView.text = info.name
        metaView.text = listOfNotNull(
            info.uploaderName?.takeIf { it.isNotBlank() },
            durationText(info.duration).takeIf { it.isNotBlank() }?.let { "⏱ $it" }
        ).joinToString("  •  ")
        info.thumbnails.maxByOrNull { it.width }?.url?.let {
            loadInto(thumb, it); thumb.visibility = View.VISIBLE
        }
        refreshQualityCards()
    }

    private fun thumbUrlOf(info: StreamInfo): String =
        info.thumbnails.maxByOrNull { it.width }?.url ?: ""

    /** Facebook/TikTok/Instagram: পাবলিক পেজের HTML থেকে ভিডিও লিংক খোঁজা। */
    private fun trySocial(url: String, auto: Auto) {
        try {
            val req = Request.Builder().url(url)
                .header("User-Agent", OkDownloader.UA)
                .header("Accept-Language", "en-US,en;q=0.9,bn;q=0.8")
                .build()
            http.newCall(req).execute().use { resp ->
                val html = resp.body?.string() ?: ""
                val video = findSocialVideo(html)
                val title = metaContent(html, "og:title") ?: t("ভিডিও", "Video")
                val image = metaContent(html, "og:image")
                runOnUiThread {
                    if (video != null) {
                        pendingDirect = Triple(video, sanitize(title) + ".mp4", "video/mp4")
                        resultCard.visibility = View.VISIBLE
                        titleView.text = title
                        metaView.text = t("পাবলিক ভিডিও পাওয়া গেছে ✅", "Public video found ✅")
                        image?.let { loadInto(thumb, it); thumb.visibility = View.VISIBLE }
                        if (auto != Auto.NONE)
                            downloadSingle(video, sanitize(title) + ".mp4", "video/mp4",
                                t("ভিডিও", "Video"), image ?: "")
                        else setStatus(t("নামাতে ডাউনলোড করুন চাপো", "Tap Download to save"))
                    } else {
                        setStatus(t("এই লিংক থেকে ভিডিও আনা গেল না 😔 প্রাইভেট হলে বা লগইন " +
                            "লাগলে নামানো যায় না। পাবলিক ভিডিওর লিংক দিয়ে আবার দেখো, " +
                            "অথবা YouTube লিংক/নাম দাও।",
                            "Could not get video 😔 Private/login videos cannot be downloaded. " +
                            "Try a public link or a YouTube link/name."))
                    }
                }
            }
        } catch (e: Exception) {
            runOnUiThread {
                setStatus(t("এই লিংক থেকে ভিডিও আনা গেল না 😔 প্রাইভেট/লগইন লাগলে চলবে না। " +
                    "YouTube লিংক বা নাম দিয়ে দেখো।",
                    "Could not get video 😔 Try a YouTube link or name."))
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
        val keys = listOf("playable_url_quality_hd", "playable_url", "browser_native_hd_url",
            "browser_native_sd_url", "downloadAddr", "playAddr", "video_url",
            "contentUrl", "hd_src", "sd_src")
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

    // ---------- stream বাছাই ----------
    /** বেছে-নেওয়া মানের সবচেয়ে কাছের ভিডিও stream (শব্দসহ আগে, তারপর avc mp4)। */
    private fun pickVideoStream(info: StreamInfo, wantHeight: Int): VideoStream? {
        val all = (info.videoStreams + info.videoOnlyStreams)
            .filter { it.content.isNotBlank() && it.isUrl && it.height > 0 }
        if (all.isEmpty()) return null
        val heights = all.map { it.height }.distinct()
        val height = when {
            wantHeight in heights -> wantHeight
            heights.any { it < wantHeight } -> heights.filter { it < wantHeight }.max()
            else -> heights.min()
        }
        val atHeight = all.filter { it.height == height }
        return atHeight.firstOrNull { !it.isVideoOnly }
            ?: atHeight.firstOrNull {
                (it.format?.suffix == "mp4") && (it.codec?.startsWith("avc") == true)
            }
            ?: atHeight.firstOrNull { it.format?.suffix == "mp4" }
            ?: atHeight.maxByOrNull { it.bitrate }
    }

    private fun pickAudioStream(info: StreamInfo, forMux: Boolean): AudioStream? {
        val all = info.audioStreams.filter { it.content.isNotBlank() && it.isUrl }
        if (all.isEmpty()) return null
        val m4a = all.filter { it.format?.suffix == "m4a" }
        val pool = if (m4a.isNotEmpty()) m4a else all
        return if (forMux || audioKbps >= 320) {
            pool.maxByOrNull { it.averageBitrate }
        } else {
            pool.filter { it.averageBitrate in 1..audioKbps }.maxByOrNull { it.averageBitrate }
                ?: pool.minByOrNull { it.averageBitrate }
        }
    }

    private fun downloadSelectedVideo() {
        val info = currentInfo ?: return
        val video = pickVideoStream(info, selectedHeight)
        if (video == null) {
            setStatus(t("কোনো ভিডিও format পাওয়া গেল না। গানের কার্ড চেষ্টা করো।",
                "No video format found. Try the song card."))
            return
        }
        val safeTitle = sanitize(info.name)
        val source = currentInfoUrl
        val thumbUrl = thumbUrlOf(info)
        if (!video.isVideoOnly) {
            val ext = video.format?.suffix ?: "mp4"
            downloadSingle(video.content, "$safeTitle ${video.height}p.$ext",
                video.format?.mimeType, "${video.height}p",
                thumbUrl, refetch = {
                    pickVideoStream(StreamInfo.getInfo(source), selectedHeight)?.content
                })
            return
        }
        // শব্দ ছাড়া ভিডিও + আলাদা অডিও → জোড়া লাগিয়ে (mux) এক ফাইল
        val audio = pickAudioStream(info, forMux = true)
        if (audio == null) {
            val ext = video.format?.suffix ?: "mp4"
            downloadSingle(video.content, "$safeTitle ${video.height}p (no audio).$ext",
                video.format?.mimeType, "${video.height}p",
                thumbUrl, refetch = {
                    pickVideoStream(StreamInfo.getInfo(source), selectedHeight)?.content
                })
            return
        }
        downloadMuxed(video, audio, "$safeTitle ${video.height}p.mp4",
            "${video.height}p", thumbUrl, source)
    }

    private fun downloadAudio() {
        val info = currentInfo ?: return
        val audio = pickAudioStream(info, forMux = false)
        if (audio == null) {
            setStatus(t("কোনো অডিও format পাওয়া গেল না।", "No audio format found."))
            return
        }
        val ext = audio.format?.suffix ?: "m4a"
        val source = currentInfoUrl
        downloadSingle(audio.content, "${sanitize(info.name)}.$ext", audio.format?.mimeType,
            "${audio.averageBitrate} kbps", thumbUrlOf(info),
            refetch = { pickAudioStream(StreamInfo.getInfo(source), forMux = false)?.content })
    }

    // ---------- ডাউনলোড ইঞ্জিন ----------
    private fun mb(bytes: Long): String =
        if (bytes < 1024 * 1024) "${bn((bytes / 1024).toInt())} KB"
        else String.format("%.1f MB", bytes / 1048576.0)

    private fun updateProgressUi() {
        runOnUiThread {
            val show = downloading || lastProgressLabel.isNotBlank()
            if (::progressCard.isInitialized) {
                progressCard.visibility = if (show) View.VISIBLE else View.GONE
                progressText.text = lastProgressLabel
                if (lastProgressPct >= 0) progressBar.progress = lastProgressPct
                cancelBtn.visibility = if (downloading) View.VISIBLE else View.GONE
            }
            if (::dlProgressText.isInitialized) {
                dlProgressText.text = if (lastProgressLabel.isBlank())
                    t("এখন কিছু নামছে না।", "Nothing downloading now.") else lastProgressLabel
                if (lastProgressPct >= 0) dlProgressBar.progress = lastProgressPct
            }
        }
    }

    private fun setProgress(label: String, pct: Int) {
        lastProgressLabel = label; lastProgressPct = pct
        updateProgressUi()
    }

    /**
     * Range chunk করে নামানো (googlevideo adaptive stream-এ Range ছাড়া অনেক সময়
     * 403 দেয়), client-এর সঙ্গে মিলিয়ে User-Agent, 403/410 হলে fresh URL এনে
     * অন্য UA দিয়ে আবার চেষ্টা।
     */
    private fun downloadToFile(startUrl: String, dest: File, phaseFrom: Int, phaseTo: Int,
                               label: String, refetch: (() -> String?)?) {
        var url = startUrl
        val uas = StreamUa.rotation(url)
        var lastError: Exception? = null
        for (attempt in 0 until 4) {
            if (cancelled) throw InterruptedException("cancelled")
            val ua = uas[minOf(attempt, uas.size - 1)]
            try {
                downloadOnce(url, dest, ua, phaseFrom, phaseTo, label)
                return
            } catch (e: HttpError) {
                lastError = e
                if (e.code != 403 && e.code != 410) throw e
                setProgress(t("YouTube বাধা দিল (${bn(e.code)}) — অন্য পথে আবার চেষ্টা করছি…",
                    "YouTube blocked (${e.code}) — retrying another way…"), phaseFrom)
                if (attempt < 3 && refetch != null) {
                    try { refetch()?.let { url = it } } catch (_: Exception) { }
                }
                Thread.sleep(600)
            }
        }
        throw lastError ?: Exception("download failed")
    }

    private fun downloadOnce(url: String, dest: File, ua: String,
                             phaseFrom: Int, phaseTo: Int, label: String) {
        dest.parentFile?.mkdirs()
        val chunk = 4L * 1024 * 1024
        var offset = 0L
        var total = -1L
        val start = System.currentTimeMillis()
        FileOutputStream(dest).use { sink ->
            while (total < 0 || offset < total) {
                if (cancelled) throw InterruptedException("cancelled")
                val req = Request.Builder().url(url)
                    .header("User-Agent", ua)
                    .header("Range", "bytes=$offset-${offset + chunk - 1}")
                    .build()
                val call = http.newCall(req)
                currentCall = call
                call.execute().use { resp ->
                    if (resp.code == 416) { total = offset; return@use }
                    if (!resp.isSuccessful) throw HttpError(resp.code)
                    val body = resp.body ?: throw Exception("empty")
                    if (resp.code == 206) {
                        val range = resp.header("Content-Range") ?: ""
                        Regex("""/(\d+)""").find(range)?.groupValues?.get(1)
                            ?.toLongOrNull()?.let { total = it }
                    } else {
                        // সার্ভার Range মানল না — পুরো ফাইল একবারেই আসছে
                        val len = body.contentLength()
                        total = if (len > 0) offset + len else Long.MAX_VALUE
                    }
                    var written = 0L
                    val buf = ByteArray(64 * 1024)
                    body.byteStream().use { input ->
                        while (true) {
                            if (cancelled) throw InterruptedException("cancelled")
                            val read = input.read(buf)
                            if (read == -1) break
                            sink.write(buf, 0, read)
                            written += read
                            val done = offset + written
                            val secs = (System.currentTimeMillis() - start) / 1000.0
                            val speed = if (secs > 0.5) (done / secs).toLong() else 0L
                            if (total in 1 until Long.MAX_VALUE) {
                                val frac = done.toDouble() / total
                                val pct = phaseFrom + ((phaseTo - phaseFrom) * frac).toInt()
                                setProgress(t("নামছে… ${bn((frac * 100).toInt())}%  " +
                                    "(${mb(done)} / ${mb(total)})" +
                                    if (speed > 0) "\nগতি ${mb(speed)}/সে" else "",
                                    "Downloading… ${(frac * 100).toInt()}% (${mb(done)} / ${mb(total)})"),
                                    pct)
                            } else {
                                setProgress(t("নামছে… ${mb(done)}", "Downloading… ${mb(done)}"),
                                    phaseFrom)
                            }
                        }
                    }
                    offset += written
                    if (written == 0L) total = offset
                    if (resp.code == 200) total = offset
                }
            }
        }
        if (dest.length() == 0L) throw Exception("empty file")
    }

    private fun saveToDownloads(temp: File, fileName: String, mime: String?): String {
        val type = mime ?: "application/octet-stream"
        val folder = saveFolder
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, type)
                put(MediaStore.Downloads.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + if (folder.isBlank()) "" else "/$folder")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw Exception("file create failed")
            try {
                contentResolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(temp).use { it.copyTo(out, 64 * 1024) }
                } ?: throw Exception("file open failed")
                val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                contentResolver.update(uri, done, null, null)
                return uri.toString()
            } catch (e: Exception) {
                try { contentResolver.delete(uri, null, null) } catch (_: Exception) { }
                throw e
            }
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), folder)
            dir.mkdirs()
            val out = File(dir, fileName)
            FileInputStream(temp).use { input ->
                FileOutputStream(out).use { input.copyTo(it, 64 * 1024) }
            }
            return Uri.fromFile(out).toString()
        }
    }

    private fun beginDownload(fileName: String): Boolean {
        if (downloading) {
            toast(t("একটা ডাউনলোড চলছে — আগে শেষ হোক বা বাতিল করো",
                "A download is running — wait or cancel"))
            return false
        }
        downloading = true; cancelled = false
        setProgress(t("ডাউনলোড শুরু হচ্ছে…\n$fileName", "Starting…\n$fileName"), 0)
        return true
    }

    private fun finishOk(fileName: String, metaLabel: String, sizeBytes: Long,
                         thumbUrl: String, uri: String) {
        val meta = "$metaLabel • ${mb(sizeBytes)} • " + t("সম্পন্ন", "Done")
        saveHistory(fileName, currentSourceUrl, uri, thumbUrl, meta)
        setProgress("✅ " + t("হয়ে গেছে!\nDownloads${if (saveFolder.isBlank()) "" else "/$saveFolder"}: $fileName",
            "Done!\nDownloads: $fileName"), 100)
        runOnUiThread {
            toast(t("ডাউনলোড শেষ ✅", "Download finished ✅"))
            refreshRecent(); refreshDownloads(); refreshHistory()
        }
    }

    private fun finishError(e: Exception) {
        val msg = when {
            cancelled -> t("বাতিল করা হলো।", "Cancelled.")
            e is HttpError && (e.code == 403 || e.code == 410) ->
                t("ডাউনলোড হলো না 😔 YouTube বারবার বাধা দিচ্ছে (${bn(e.code)})। " +
                  "অন্য পথে চেষ্টা করেও হলো না — একটু পরে আবার দেখো, অথবা অন্য মান/ভিডিও দেখো।",
                  "Download failed 😔 YouTube keeps blocking (${e.code}). " +
                  "Retry later or try another quality/video.")
            e is HttpError ->
                t("ডাউনলোড হলো না: সার্ভার ${bn(e.code)} দিল। আবার চেষ্টা করো।",
                  "Download failed: server ${e.code}. Try again.")
            else ->
                t("ডাউনলোড হলো না: ${e.message ?: e.javaClass.simpleName} — ইন্টারনেট দেখে আবার চেষ্টা করো।",
                  "Download failed: ${e.message ?: e.javaClass.simpleName} — check internet and retry.")
        }
        setProgress(msg, lastProgressPct)
    }

    private fun downloadSingle(url: String, fileName: String, mime: String?,
                               metaLabel: String, thumbUrl: String,
                               refetch: (() -> String?)? = null) {
        if (!beginDownload(fileName)) return
        executor.execute {
            val temp = File(cacheDir, "dl_${System.currentTimeMillis()}.tmp")
            try {
                downloadToFile(url, temp, 0, 100, fileName, refetch)
                val uri = saveToDownloads(temp, fileName, mime)
                finishOk(fileName, metaLabel, temp.length(), thumbUrl, uri)
            } catch (e: Exception) {
                finishError(e)
            } finally {
                temp.delete()
                currentCall = null; downloading = false
                updateProgressUi()
            }
        }
    }

    private fun downloadMuxed(video: VideoStream, audio: AudioStream, fileName: String,
                              metaLabel: String, thumbUrl: String, source: String) {
        if (!beginDownload(fileName)) return
        executor.execute {
            val vTemp = File(cacheDir, "v_${System.currentTimeMillis()}.tmp")
            val aTemp = File(cacheDir, "a_${System.currentTimeMillis()}.tmp")
            val mTemp = File(cacheDir, "m_${System.currentTimeMillis()}.mp4")
            try {
                setProgress(t("ভিডিও নামছে…", "Downloading video…"), 0)
                downloadToFile(video.content, vTemp, 0, 75, fileName, refetch = {
                    pickVideoStream(StreamInfo.getInfo(source), selectedHeight)?.content
                })
                setProgress(t("শব্দ নামছে…", "Downloading audio…"), 75)
                downloadToFile(audio.content, aTemp, 75, 92, fileName, refetch = {
                    pickAudioStream(StreamInfo.getInfo(source), forMux = true)?.content
                })
                setProgress(t("ভিডিও + শব্দ জোড়া লাগানো হচ্ছে…", "Joining video + audio…"), 94)
                val muxed = try {
                    muxMp4(vTemp, aTemp, mTemp); true
                } catch (e: Exception) { false }
                if (muxed && mTemp.length() > 0) {
                    val uri = saveToDownloads(mTemp, fileName, "video/mp4")
                    finishOk(fileName, metaLabel, mTemp.length(), thumbUrl, uri)
                } else {
                    // জোড়া লাগল না — ভিডিওটা অন্তত বাঁচাও, সৎভাবে বলো
                    val uri = saveToDownloads(vTemp, fileName, "video/mp4")
                    finishOk(fileName, metaLabel, vTemp.length(), thumbUrl, uri)
                    setProgress(t("⚠️ শব্দ জোড়া লাগানো গেল না — ভিডিওটা শব্দ ছাড়া সেভ হলো: $fileName",
                        "⚠️ Could not join audio — saved video without sound: $fileName"), 100)
                }
            } catch (e: Exception) {
                finishError(e)
            } finally {
                vTemp.delete(); aTemp.delete(); mTemp.delete()
                currentCall = null; downloading = false
                updateProgressUi()
            }
        }
    }

    /** avc ভিডিও + m4a অডিও → এক MP4 (MediaMuxer)। */
    private fun muxMp4(videoFile: File, audioFile: File, outFile: File) {
        val vExt = MediaExtractor()
        val aExt = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            vExt.setDataSource(videoFile.absolutePath)
            aExt.setDataSource(audioFile.absolutePath)
            fun findTrack(ext: MediaExtractor, prefix: String): Int {
                for (i in 0 until ext.trackCount) {
                    val mime = ext.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: ""
                    if (mime.startsWith(prefix)) return i
                }
                return -1
            }
            val vTrack = findTrack(vExt, "video/")
            val aTrack = findTrack(aExt, "audio/")
            if (vTrack < 0 || aTrack < 0) throw Exception("track not found")
            vExt.selectTrack(vTrack); aExt.selectTrack(aTrack)
            val vFormat = vExt.getTrackFormat(vTrack)
            val aFormat = aExt.getTrackFormat(aTrack)

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val vOut = muxer.addTrack(vFormat)
            val aOut = muxer.addTrack(aFormat)
            muxer.start()

            val buffer = ByteBuffer.allocate(1024 * 1024)
            val info = MediaCodec.BufferInfo()
            var vDone = false; var aDone = false
            while (!vDone || !aDone) {
                if (cancelled) throw InterruptedException("cancelled")
                val vTime = if (vDone) Long.MAX_VALUE else vExt.sampleTime
                val aTime = if (aDone) Long.MAX_VALUE else aExt.sampleTime
                if (vTime == -1L) vDone = true
                if (aTime == -1L) aDone = true
                if (vDone && aDone) break
                val useVideo = !vDone && (aDone || vTime <= aTime)
                val ext = if (useVideo) vExt else aExt
                buffer.clear()
                val size = ext.readSampleData(buffer, 0)
                if (size < 0) {
                    if (useVideo) vDone = true else aDone = true
                    continue
                }
                info.offset = 0
                info.size = size
                info.presentationTimeUs = ext.sampleTime
                info.flags = if (ext.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                    MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                muxer.writeSampleData(if (useVideo) vOut else aOut, buffer, info)
                ext.advance()
            }
            muxer.stop()
        } finally {
            try { muxer?.release() } catch (_: Exception) { }
            vExt.release(); aExt.release()
        }
    }
}
