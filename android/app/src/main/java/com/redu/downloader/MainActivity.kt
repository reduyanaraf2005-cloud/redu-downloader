package com.redu.downloader

import android.app.Activity
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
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
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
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

class MainActivity : Activity() {

    // ছবির রং: গাঢ় সবুজ + সোনালি (থিম অনুযায়ী বদলায়, ডিফল্ট ছবির মতোই)
    private var bg: Int = Color.parseColor("#04120B")
    private var bgTop: Int = Color.parseColor("#0B2B19")
    private var card: Int = Color.parseColor("#0A2013")
    private var card2: Int = Color.parseColor("#0E2A19")
    private var inputBg: Int = Color.parseColor("#06180E")
    private var gold: Int = Color.parseColor("#E8C15A")
    private var goldFill: Int = Color.parseColor("#E8C15A")
    private var goldBorder: Int = Color.parseColor("#8A6D2F")
    private var green: Int = Color.parseColor("#2FBF71")
    private var greenDark: Int = Color.parseColor("#0B6B34")
    private var darkOnGold: Int = Color.parseColor("#241A02")
    private var muted: Int = Color.parseColor("#9DB8A8")
    private var border: Int = Color.parseColor("#1E4A2E")
    private var textMain: Int = Color.WHITE
    private var chipBg: Int = Color.parseColor("#0A1F13")
    private var selBg: Int = Color.parseColor("#12291A")
    private var track: Int = Color.parseColor("#14301E")
    private var navTop: Int = Color.parseColor("#0A2A18")
    private var navBottom: Int = Color.parseColor("#051A0F")
    private var accentText: Int = Color.parseColor("#7FD6A4")
    private var linkCardBg: Int = Color.parseColor("#081A10")
    private var dangerText: Int = Color.parseColor("#F2A0A0")
    private var dangerBorder: Int = Color.parseColor("#7A2E2E")
    private var platformPillText: Int = Color.parseColor("#E8D9A8")

    /** থিম: dark = ছবির গাঢ় সবুজ, black = একদম কালো, light = হালকা। */
    private fun applyTheme() {
        fun c(hex: String) = Color.parseColor(hex)
        when (themeName) {
            "black" -> {
                bg = c("#000000"); bgTop = c("#06120B"); card = c("#0A0F0C")
                card2 = c("#101612"); inputBg = c("#050807"); gold = c("#E8C15A")
                goldFill = c("#E8C15A"); goldBorder = c("#8A6D2F"); green = c("#2FBF71")
                greenDark = c("#0B6B34"); muted = c("#9DB8A8"); border = c("#1E3A28")
                textMain = Color.WHITE; chipBg = c("#0A120D"); selBg = c("#12291A")
                track = c("#1A2A1F"); navTop = c("#050D08"); navBottom = c("#000000")
                accentText = c("#7FD6A4"); linkCardBg = c("#070B08")
                dangerText = c("#F2A0A0"); dangerBorder = c("#7A2E2E")
                platformPillText = c("#E8D9A8")
            }
            "light" -> {
                bg = c("#EEF5F0"); bgTop = c("#DCEEE2"); card = c("#FFFFFF")
                card2 = c("#E8F2EB"); inputBg = c("#FFFFFF"); gold = c("#8A6D1F")
                goldFill = c("#E8C15A"); goldBorder = c("#B9973F"); green = c("#159A4C")
                greenDark = c("#0B6B34"); muted = c("#4C6656"); border = c("#C4DCCB")
                textMain = c("#10231A"); chipBg = c("#E3EFE6"); selBg = c("#E0F0E4")
                track = c("#D5E6DA"); navTop = c("#FFFFFF"); navBottom = c("#E8F2EB")
                accentText = c("#0B7A3E"); linkCardBg = c("#FFFFFF")
                dangerText = c("#B3261E"); dangerBorder = c("#E0A8A4")
                platformPillText = c("#6B5510")
            }
            else -> {
                bg = c("#04120B"); bgTop = c("#0B2B19"); card = c("#0A2013")
                card2 = c("#0E2A19"); inputBg = c("#06180E"); gold = c("#E8C15A")
                goldFill = c("#E8C15A"); goldBorder = c("#8A6D2F"); green = c("#2FBF71")
                greenDark = c("#0B6B34"); muted = c("#9DB8A8"); border = c("#1E4A2E")
                textMain = Color.WHITE; chipBg = c("#0A1F13"); selBg = c("#12291A")
                track = c("#14301E"); navTop = c("#0A2A18"); navBottom = c("#051A0F")
                accentText = c("#7FD6A4"); linkCardBg = c("#081A10")
                dangerText = c("#F2A0A0"); dangerBorder = c("#7A2E2E")
                platformPillText = c("#E8D9A8")
            }
        }
    }

    private val executor = Executors.newCachedThreadPool()
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    // পর্দা
    private var tab = 0 // 0 হোম 1 ডাউনলোড 2 ইতিহাস 3 সেটিংস
    private lateinit var screens: List<ScrollView>
    private lateinit var navItems: List<LinearLayout>
    private var navBadge: TextView? = null

    // হোমের অংশ
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var resultCard: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var metaView: TextView
    private lateinit var thumb: ImageView
    private lateinit var searchBox: LinearLayout
    private lateinit var playlistBox: LinearLayout
    private lateinit var extraBox: LinearLayout
    private lateinit var subtitleBtn: Button
    private lateinit var thumbBtn: Button
    private lateinit var clipBox: LinearLayout
    private lateinit var clipStartInput: EditText
    private lateinit var clipEndInput: EditText
    private lateinit var playlistBtn: Button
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
    private lateinit var dlJobsBox: LinearLayout
    private lateinit var dlListBox: LinearLayout
    private val jobRowViews = mutableMapOf<Int, Pair<TextView, ProgressBar>>()
    private lateinit var historyBox: LinearLayout
    private lateinit var settingsBox: LinearLayout

    @Volatile private var fetching = false

    // ---------- ডাউনলোড লাইন (queue) ----------
    enum class JobState { QUEUED, RUNNING, PAUSED, BLOCKED, DONE, FAILED, CANCELLED }
    inner class DlJob(val id: Int, val name: String, val source: String,
                      val thumb: String, val work: (DlJob) -> Unit) {
        @Volatile var state = JobState.QUEUED
        @Volatile var pausedFlag = false
        @Volatile var cancelledFlag = false
        @Volatile var pct = 0
        @Volatile var label = ""
        @Volatile var prefix = ""
        val calls: MutableSet<Call> =
            java.util.Collections.synchronizedSet(mutableSetOf())
        val active: Boolean get() = state == JobState.QUEUED ||
            state == JobState.RUNNING || state == JobState.PAUSED ||
            state == JobState.BLOCKED
    }
    private val jobs: MutableList<DlJob> =
        java.util.Collections.synchronizedList(mutableListOf())
    private val jobSeq = java.util.concurrent.atomic.AtomicInteger(0)
    private val chunkDownloader = ChunkDownloader(http)
    private val downloading: Boolean get() = jobs.any { it.active }
    private fun activeJobCount(): Int = jobs.count { it.active }
    private var currentPlaylist: PlaylistInfo? = null
    private var currentPlaylistUrl: String = ""
    private var playlistItems: List<StreamInfoItem> = emptyList()
    private val searchHandler = Handler(Looper.getMainLooper())
    private var searchRunnable: Runnable? = null
    private val searchGen = java.util.concurrent.atomic.AtomicInteger(0)
    private data class SearchItem(val name: String, val url: String, val thumb: String,
                                  val uploader: String, val duration: Long)
    private val searchCache = object : LinkedHashMap<String, List<SearchItem>>(32, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, List<SearchItem>>) =
            size > 30
    }
    private var currentSourceUrl: String = ""
    private var currentInfo: StreamInfo? = null
    private var currentInfoUrl: String = ""
    private var pendingDirect: Triple<String, String, String?>? = null // url, fileName, mime
    private var pendingThumb: String = ""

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
    private var fastSpeed: Boolean
        get() = prefs.getBoolean("fastSpeed", true)
        set(v) = prefs.edit().putBoolean("fastSpeed", v).apply()
    private var queueCount: Int
        get() = prefs.getInt("queueCount", 2).coerceIn(1, 3)
        set(v) = prefs.edit().putInt("queueCount", v.coerceIn(1, 3)).apply()
    private var wifiOnly: Boolean
        get() = prefs.getBoolean("wifiOnly", false)
        set(v) = prefs.edit().putBoolean("wifiOnly", v).apply()
    private var preferAudio: Boolean
        get() = prefs.getBoolean("preferAudio", false)
        set(v) = prefs.edit().putBoolean("preferAudio", v).apply()
    private var themeName: String
        get() = prefs.getString("theme", "dark") ?: "dark"
        set(v) = prefs.edit().putString("theme", v).apply()
    private var playlistLimit: Int
        get() = prefs.getInt("playlistLimit", 25).coerceIn(1, 50)
        set(v) = prefs.edit().putInt("playlistLimit", v.coerceIn(1, 50)).apply()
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

    private fun text(s: String, size: Float, color: Int = textMain, bold: Boolean = false): TextView =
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
        applyTheme()
        window.statusBarColor = bg
        window.decorView.systemUiVisibility = if (themeName == "light")
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0
        window.navigationBarColor = navBottom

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
        screens.forEachIndexed { idx, scr -> scr.visibility = if (idx == i) View.VISIBLE else View.GONE }
        navItems.forEachIndexed { idx, item ->
            val iconWrap = item.getChildAt(0) as FrameLayout
            val icon = iconWrap.getChildAt(0) as TextView
            val label = item.getChildAt(1) as TextView
            val dot = item.getChildAt(2)
            val selected = idx == i
            val c = if (selected) gold else muted
            icon.setTextColor(c); label.setTextColor(c)
            label.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            dot.visibility = if (selected) View.VISIBLE else View.INVISIBLE
            // বেছে নেওয়াটা স্পষ্ট: সোনালি কিনারাসহ গোল পেছনের রং
            item.background = if (selected) rounded(selBg, 16f, goldBorder)
                              else rounded(Color.TRANSPARENT, 16f)
        }
        if (i == 0) refreshRecent()
        if (i == 1) refreshDownloads()
        if (i == 2) refreshHistory()
        if (i == 3) refreshSettings()
    }

    /** ডাউনলোড বোতামে ব্যাজ: কয়টা চলছে/লাইনে আছে। */
    private fun updateNavBadge() {
        runOnUiThread {
            val badge = navBadge ?: return@runOnUiThread
            val n = activeJobCount()
            badge.visibility = if (n > 0) View.VISIBLE else View.GONE
            badge.text = bn(n)
        }
    }

    private fun buildNav(): LinearLayout {
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(navTop, navBottom)).apply {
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
                // বড় চাপার জায়গা
                minimumHeight = dp(64)
                setPadding(dp(4), dp(8), dp(4), dp(6))
                setOnClickListener { switchTab(idx) }
            }
            val iconWrap = FrameLayout(this)
            iconWrap.addView(text(icon, 25f, muted, true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(12), 0, dp(12), 0)
            }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
            if (idx == 1) {
                val badge = text("", 11f, Color.WHITE, true).apply {
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor("#E5484D"))
                        setStroke(dp(1), goldFill)
                    }
                    minWidth = dp(20); minHeight = dp(20)
                    setPadding(dp(4), dp(1), dp(4), dp(1))
                    visibility = View.GONE
                }
                navBadge = badge
                iconWrap.addView(badge,
                    FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT,
                        Gravity.TOP or Gravity.END))
            }
            item.addView(iconWrap)
            item.addView(text(label, 13f, muted).apply { gravity = Gravity.CENTER })
            item.addView(View(this).apply {
                background = rounded(goldFill, 3f)
            }, LinearLayout.LayoutParams(dp(18), dp(4)).apply {
                topMargin = dp(3); gravity = Gravity.CENTER_HORIZONTAL
            })
            nav.addView(item, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (idx > 0) leftMargin = dp(4)
            })
            item
        }
        updateNavBadge()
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

    private fun pill(label: String, fg: Int, bgColor: Int = chipBg,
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
        val appTitle = text("", 21f, textMain, true)
        appTitle.text = android.text.SpannableString("REDU Downloader").apply {
            setSpan(android.text.style.ForegroundColorSpan(gold), 5, length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        titles.addView(appTitle)
        titles.addView(text(t("ভিডিও ও গান দ্রুত ডাউনলোড করুন", "Download video & music fast"),
            13.5f, accentText, true))
        titles.addView(text("Fast • Safe • HD Quality", 11.5f, muted))
        header.addView(titles, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        val bellWrap = FrameLayout(this)
        val bell = circleBtn("🔔", 40, gold, card)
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
        val menu = circleBtn("⋮", 40, gold, card, textSize = 20f)
        menu.setOnClickListener { switchTab(3) }
        header.addView(menu, LinearLayout.LayoutParams(dp(40), dp(40)).apply { leftMargin = dp(10) })
        root.addView(header)

        // লিংক কার্ড
        val linkCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(linkCardBg, 18f, goldBorder)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val linkHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        linkHead.addView(circleBtn("🔗", 34, gold, card, textSize = 15f))
        linkHead.addView(text(t("লিংক পেস্ট করুন", "Paste link"), 17f, textMain, true).apply {
            setPadding(dp(10), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        linkHead.addView(pill("● YouTube • Facebook • TikTok", platformPillText, size = 10f))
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
            setHintTextColor(muted); setTextColor(textMain); textSize = 15f
            inputType = InputType.TYPE_CLASS_TEXT
            background = null
            setPadding(dp(10), dp(8), dp(6), dp(8))
            setSingleLine(false); maxLines = 3
        }
        inputRow.addView(input, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        // নাম লিখলেই খোঁজা (একটু থেমে — debounce, যাতে প্রতি অক্ষরে না খোঁজে)
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable?) {
                searchRunnable?.let { searchHandler.removeCallbacks(it) }
                val raw = e?.toString()?.trim() ?: ""
                if (raw.length < 2) {
                    if (::searchBox.isInitialized) searchBox.removeAllViews()
                    return
                }
                if (raw.contains("http") || extractUrl(raw) != null) return
                val r = Runnable { searchYouTube(raw) }
                searchRunnable = r
                searchHandler.postDelayed(r, 600)
            }
        })
        val clearX = circleBtn("✕", 28, muted, track, stroke = 0, textSize = 13f)
        clearX.setOnClickListener { input.setText(""); searchBox.removeAllViews() }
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
        val clearBtn = outlineBtn("🗑  " + t("মুছুন", "Clear"), textMain, border)
        clearBtn.setOnClickListener { input.setText(""); searchBox.removeAllViews() }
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
                background = rounded(chipBg, 10f, border)
                setPadding(dp(6), dp(7), dp(6), dp(7))
                isClickable = true
                setOnClickListener {
                    toast(t("$name লিংক পেস্ট করে ডাউনলোড করুন চাপো",
                            "Paste a $name link and tap Download"))
                }
            }
            chip.addView(text(icon, 11f, Color.parseColor(color), true).apply {
                gravity = Gravity.CENTER
                background = rounded(selBg, 6f)
                setPadding(dp(5), dp(1), dp(5), dp(1))
            })
            chip.addView(text(name, 10.5f, textMain, true).apply { setPadding(dp(4), 0, 0, 0); maxLines = 1 })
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
            background = rounded(track, 6f)
        }
        progressCard.addView(progressBar, LinearLayout.LayoutParams(MATCH_PARENT, dp(12)).apply { topMargin = dp(10) })
        cancelBtn = outlineBtn("✕  " + t("বাতিল করো", "Cancel"), dangerText,
            dangerBorder)
        cancelBtn.setOnClickListener { cancelAllActive() }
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
        titleView = text("", 16f, textMain, true)
        resultCard.addView(titleView, lp(10))
        metaView = text("", 13f, muted)
        resultCard.addView(metaView, lp(4))

        // বাড়তি বোতাম: সাবটাইটেল, ছবি, অংশ কাটা, প্লেলিস্ট (এক জায়গায়ই)
        extraBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val extraRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        subtitleBtn = outlineBtn("💬  " + t("সাবটাইটেল", "Subtitles"), gold, goldBorder)
        subtitleBtn.setOnClickListener { downloadSubtitle() }
        thumbBtn = outlineBtn("🖼  " + t("ছবি নামাও", "Image"), gold, goldBorder)
        thumbBtn.setOnClickListener { downloadThumbnail() }
        extraRow.addView(subtitleBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            .apply { rightMargin = dp(8) })
        extraRow.addView(thumbBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        extraBox.addView(extraRow, lp(12))

        clipBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        clipBox.addView(text(t("✂️ অংশ কাটো — শুরু ও শেষ সময় (যেমন ০:৩০ – ১:০০)",
            "✂️ Cut a part — start & end (e.g. 0:30 – 1:00)"), 13.5f, textMain, true), lp(14))
        val timeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun timeInput(hint: String, value: String): EditText = EditText(this).apply {
            this.hint = hint; setText(value)
            setHintTextColor(muted); setTextColor(textMain); textSize = 15f
            inputType = InputType.TYPE_CLASS_TEXT
            background = rounded(inputBg, 10f, border)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            gravity = Gravity.CENTER
        }
        clipStartInput = timeInput(t("শুরু", "Start"), "0:00")
        clipEndInput = timeInput(t("শেষ", "End"), "0:30")
        timeRow.addView(clipStartInput, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        timeRow.addView(text("  –  ", 16f, muted, true))
        timeRow.addView(clipEndInput, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        clipBox.addView(timeRow, lp(8))
        val clipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val clipBtn = outlineBtn("🎬  " + t("ভিডিও অংশ", "Clip"), green, greenDark)
        clipBtn.setOnClickListener { downloadClip() }
        val gifBtn = outlineBtn("🎞  GIF", gold, goldBorder)
        gifBtn.setOnClickListener { downloadGif() }
        val ringBtn = outlineBtn("🔔  " + t("রিংটোন", "Ringtone"), gold, goldBorder)
        ringBtn.setOnClickListener { downloadRingtone() }
        clipRow.addView(clipBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.2f)
            .apply { rightMargin = dp(8) })
        clipRow.addView(gifBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 0.8f)
            .apply { rightMargin = dp(8) })
        clipRow.addView(ringBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        clipBox.addView(clipRow, lp(10))
        clipBox.addView(text(t("GIF সর্বোচ্চ ১০ সেকেন্ড, রিংটোন ৬০ সেকেন্ড, ভিডিও অংশ ১০ মিনিট।",
            "GIF max 10s, ringtone 60s, clip 10min."), 11.5f, muted), lp(6))
        extraBox.addView(clipBox)

        playlistBtn = outlineBtn("📃  " + t("প্লেলিস্টের সব নামাও", "Download playlist"),
            gold, goldBorder)
        playlistBtn.setOnClickListener {
            val url = currentInfoUrl.ifBlank { currentSourceUrl }
            if (playlistId(url) != null) fetchPlaylist(url)
        }
        extraBox.addView(playlistBtn, lp(12))
        resultCard.addView(extraBox)
        root.addView(resultCard, lp(6))

        searchBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(searchBox)
        playlistBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(playlistBox)

        // ভিডিও কোয়ালিটি (ছবির মতো)
        val qHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        qHead.addView(iconBox("🎬"))
        qHead.addView(text(t("ভিডিও কোয়ালিটি বেছে নিন", "Choose video quality"),
            17f, textMain, true).apply { setPadding(dp(10), 0, 0, 0) },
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
            17f, textMain, true).apply { setPadding(dp(10), 0, 0, 0) },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        aHead.addView(pill("MP3 • 320kbps", green, selBg, greenDark))
        root.addView(aHead, lp(18))
        audioBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(audioBox, lp(10))

        // সাম্প্রতিক ডাউনলোড
        val rHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        rHead.addView(text(t("সাম্প্রতিক ডাউনলোড", "Recent downloads"), 17f, textMain, true),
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
        background = rounded(card2, 10f, border)
        layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
    }

    private fun outlineBtn(label: String, fg: Int, stroke: Int): Button =
        Button(this).apply {
            text = label; setTextColor(fg); textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            background = rounded(chipBg, 12f, stroke)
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
                        if (selected) selBg else card, 14f,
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
                top.addView(text("${bn(q.height)}p", 20f, textMain, true))
                top.addView(pill(q.badge, q.badgeFg, Color.parseColor(q.badgeBg), stroke = 0, size = 9.5f)
                    .apply { layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                        .apply { leftMargin = dp(8) } })
                top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
                top.addView(if (selected)
                    circleBtn("✓", 21, darkOnGold, goldFill, stroke = 0, textSize = 14f)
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
        col.addView(text(t("MP3 গান ডাউনলোড", "MP3 song download"), 14f, textMain, true).apply { maxLines = 1 })
        col.addView(text("High Quality • 192 - 320 kbps", 11f, muted).apply { maxLines = 1 })
        cardL.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        listOf(320, 128).forEach { kbps ->
            val sel = audioKbps == kbps
            val p = pill("${bn(kbps)} kbps", if (sel) darkOnGold else textMain,
                if (sel) goldFill else chipBg,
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
        root.addView(text(title, 23f, textMain, true))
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
            background = rounded(track, 6f)
        }
        cardL.addView(dlProgressBar, LinearLayout.LayoutParams(MATCH_PARENT, dp(12)).apply { topMargin = dp(10) })
        val cancel2 = outlineBtn("✕  " + t("সব বাতিল করো", "Cancel all"),
            dangerText, dangerBorder)
        cancel2.setOnClickListener { cancelAllActive() }
        cardL.addView(cancel2, lp(12))
        root.addView(cardL, lp(16))
        root.addView(text(t("চলমান / লাইনে থাকা", "Running / in queue"),
            17f, textMain, true), lp(20))
        dlJobsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(dlJobsBox, lp(6))
        root.addView(text(t("শেষ ডাউনলোড", "Finished"), 17f, textMain, true), lp(20))
        dlListBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(dlListBox, lp(6))
    }

    private fun buildHistory(root: LinearLayout) {
        screenTitle(root, t("ইতিহাস", "History"),
            t("আগের সব ডাউনলোড — খোলো বা আবার নামাও", "All past downloads — open or re-download"))
        val clearAll = outlineBtn("🗑  " + t("ইতিহাস সব মুছুন", "Clear all history"),
            dangerText, dangerBorder)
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
        screenTitle(root, t("সেটিংস", "Settings"), "REDU Downloader v1.3")
        settingsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(settingsBox, lp(8))
    }

    private fun settingsSection(title: String): LinearLayout {
        val sec = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(card, 16f, border)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        sec.addView(text(title, 16f, textMain, true))
        return sec
    }

    private fun optionRow(options: List<Pair<String, Boolean>>, onPick: (Int) -> Unit): LinearLayout {
        val rowL = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        options.forEachIndexed { i, (label, sel) ->
            val p = pill(label, if (sel) darkOnGold else textMain,
                if (sel) goldFill else chipBg,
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

        // গতি: ফাস্ট = সমান্তরাল chunk
        val speedSec = settingsSection(t("ডাউনলোড গতি", "Download speed"))
        speedSec.addView(text(t("ফাস্ট: ফাইল ভাগ করে একসঙ্গে কয়েকটা সংযোগে নামায়। " +
            "না হলে নিজে সাধারণ পথে ফিরে যায়।",
            "Fast: downloads in parallel parts. Falls back to normal if needed."),
            12.5f, muted), lp(4))
        speedSec.addView(optionRow(listOf(
            t("⚡ ফাস্ট", "⚡ Fast") to fastSpeed,
            t("স্বাভাবিক", "Normal") to !fastSpeed)) { i ->
            fastSpeed = i == 0; refreshSettings()
        }, lp(12))
        settingsBox.addView(speedSec, lp(12))

        // একসঙ্গে কয়টা
        val queueSec = settingsSection(t("একসঙ্গে কয়টা ডাউনলোড", "Downloads at once"))
        queueSec.addView(text(t("বাকিগুলো লাইনে অপেক্ষা করবে। বেশি হলে গতি ভাগ হয়ে যায়।",
            "Others wait in queue. More at once splits the speed."), 12.5f, muted), lp(4))
        queueSec.addView(optionRow(listOf(1, 2, 3).map {
            bn(it) + t("টা", "") to (queueCount == it)
        }) { i ->
            queueCount = i + 1; refreshSettings(); scheduleJobs()
        }, lp(12))
        settingsBox.addView(queueSec, lp(12))

        // শুধু Wi-Fi
        val wifiSec = settingsSection(t("শুধু Wi-Fi-তে নামাও", "Wi-Fi only"))
        wifiSec.addView(text(t("চালু থাকলে মোবাইল ডেটায় নামবে না — Wi-Fi এলে " +
            "ডাউনলোড পর্দা থেকে আবার চালাতে হবে।",
            "When on, downloads wait for Wi-Fi; resume from Downloads tab."),
            12.5f, muted), lp(4))
        wifiSec.addView(optionRow(listOf(
            t("চালু", "On") to wifiOnly,
            t("বন্ধ", "Off") to !wifiOnly)) { i ->
            wifiOnly = i == 0; refreshSettings(); scheduleJobs()
        }, lp(12))
        settingsBox.addView(wifiSec, lp(12))

        // মান পছন্দ
        val prefSec = settingsSection(t("মান পছন্দ", "Quality preference"))
        prefSec.addView(text(t("সেরা মান: ১০৮০p পর্যন্ত, শব্দ জোড়া লাগিয়ে। " +
            "শব্দসহ সহজ: শব্দসহ ফাইলই নামে (সাধারণত ৭২০p পর্যন্ত) — দ্রুত, ঝামেলা কম।",
            "Best: up to 1080p with audio joined. Easy: file with sound " +
            "(usually up to 720p) — faster, fewer failures."), 12.5f, muted), lp(4))
        prefSec.addView(optionRow(listOf(
            t("সেরা মান", "Best") to !preferAudio,
            t("শব্দসহ সহজ", "Easy + sound") to preferAudio)) { i ->
            preferAudio = i == 1; refreshSettings(); refreshQualityCards()
        }, lp(12))
        settingsBox.addView(prefSec, lp(12))

        // থিম
        val themeSec = settingsSection(t("থিম", "Theme"))
        themeSec.addView(optionRow(listOf(
            t("গাঢ় সবুজ", "Dark green") to (themeName == "dark"),
            t("কালো", "Black") to (themeName == "black"),
            t("হালকা", "Light") to (themeName == "light"))) { i ->
            themeName = listOf("dark", "black", "light")[i]
            buildUi(input.text.toString(), 3)
        }, lp(12))
        settingsBox.addView(themeSec, lp(12))

        // সেভ ফোল্ডার
        val fSec = settingsSection(t("সেভ ফোল্ডার", "Save folder"))
        fSec.addView(optionRow(listOf(
            "Downloads/REDU Downloader" to (saveFolder == "REDU Downloader"),
            "Downloads" to (saveFolder.isEmpty()))) { i ->
            saveFolder = if (i == 0) "REDU Downloader" else ""; refreshSettings()
        }, lp(12))
        settingsBox.addView(fSec, lp(12))

        // ভাষা
        val lSec = settingsSection(t("ভাষা / Language", "Language / ভাষা"))
        lSec.addView(optionRow(listOf("বাংলা" to !langEn, "English" to langEn)) { i ->
            prefs.edit().putString("lang", if (i == 0) "bn" else "en").apply()
            buildUi(input.text.toString(), 3)
        }, lp(12))
        settingsBox.addView(lSec, lp(12))

        // ইতিহাস
        val hSec = settingsSection(t("ইতিহাস", "History"))
        hSec.addView(optionRow(listOf(t("রাখো", "Keep") to keepHistory,
            t("রেখো না", "Don't keep") to !keepHistory)) { i ->
            keepHistory = i == 0; refreshSettings()
        }, lp(12))
        val clearBtn = outlineBtn("🗑  " + t("ইতিহাস মুছুন", "Clear history"),
            dangerText, dangerBorder)
        clearBtn.setOnClickListener {
            getSharedPreferences("history", Context.MODE_PRIVATE).edit().clear().apply()
            refreshHistory(); refreshRecent(); refreshDownloads()
            toast(t("ইতিহাস মোছা হলো", "History cleared"))
        }
        hSec.addView(clearBtn, lp(12))
        settingsBox.addView(hSec, lp(12))

        val about = settingsSection(t("সম্পর্কে ও সৎ সীমা", "About & honest limits"))
        about.addView(text(
            t("REDU Downloader v1.3 — নাম লিখে খোঁজা, প্লেলিস্ট, ছবি/থাম্বনেইল, " +
              "সাবটাইটেল (.srt), ভিডিওর অংশ কাটা, GIF, রিংটোন, বিরতি/আবার শুরু, " +
              "লাইন (queue) আর ফাস্ট ডাউনলোড। YouTube আর সরাসরি ফাইল সবচেয়ে ভালো চলে। " +
              "Facebook/TikTok/Instagram পাবলিক ভিডিও হলে কখনো চলে, প্রাইভেট/লগইন লাগলে চলবে না। " +
              "YouTube মাঝে মাঝে বাধা (403) দিতে পারে — অ্যাপ নিজে অন্য পথে আবার চেষ্টা করে। " +
              "প্রাইভেট ভিডিও নামানো যায় না। নিজের বা অনুমতি আছে এমন কনটেন্টই নামাও।",
              "REDU Downloader v1.3 — search by name, playlists, image/thumbnail, " +
              "subtitles (.srt), clip cutting, GIF, ringtone, pause/resume, queue " +
              "and fast download. YouTube and direct files work best. " +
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
        col.addView(text(h.name, 14.5f, textMain, true).apply { maxLines = 2 })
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
                val again = outlineBtn("↻  " + t("আবার নামাও", "Again"), textMain, border)
                again.setOnClickListener {
                    switchTab(0); input.setText(h.source); onGo()
                }
                btnRow.addView(again, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                    .apply { rightMargin = dp(8) })
            }
            val del = outlineBtn("🗑", dangerText, dangerBorder)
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

    /** প্রতিটা কাজের সারি: নাম, অগ্রগতি, বিরতি/আবার শুরু, বাতিল। */
    private fun refreshJobRows() {
        runOnUiThread {
            if (!::dlJobsBox.isInitialized) return@runOnUiThread
            dlJobsBox.removeAllViews()
            jobRowViews.clear()
            val visible = jobs.filter { it.state != JobState.DONE }
            if (visible.isEmpty()) {
                dlJobsBox.addView(text(t("লাইনে কিছু নেই। হোম থেকে লিংক দিয়ে নামাও।",
                    "Queue is empty. Download from Home."), 13.5f, muted), lp(4))
                return@runOnUiThread
            }
            visible.forEach { job ->
                val rowL = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = rounded(card, 14f,
                        if (job.state == JobState.RUNNING) goldBorder else border)
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                }
                rowL.addView(text(job.name, 14.5f, textMain, true).apply { maxLines = 2 })
                val labelView = text(job.label, 13f, gold)
                rowL.addView(labelView, lp(4))
                val bar = ProgressBar(this, null,
                    android.R.attr.progressBarStyleHorizontal).apply {
                    max = 100; progress = job.pct
                    progressDrawable = rounded(green, 6f)
                    background = rounded(track, 6f)
                }
                rowL.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, dp(10))
                    .apply { topMargin = dp(8) })
                jobRowViews[job.id] = labelView to bar
                if (job.active) {
                    val btnRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL }
                    when (job.state) {
                        JobState.RUNNING -> {
                            val pause = outlineBtn("⏸  " + t("বিরতি", "Pause"),
                                gold, goldBorder)
                            pause.setOnClickListener { pauseJob(job) }
                            btnRow.addView(pause, LinearLayout.LayoutParams(
                                0, WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })
                        }
                        JobState.PAUSED, JobState.BLOCKED -> {
                            val resume = outlineBtn("▶  " + t("আবার শুরু", "Resume"),
                                green, greenDark)
                            resume.setOnClickListener { resumeJob(job) }
                            btnRow.addView(resume, LinearLayout.LayoutParams(
                                0, WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })
                        }
                        else -> { }
                    }
                    val cancel = outlineBtn("✕  " + t("বাতিল", "Cancel"),
                        dangerText, dangerBorder)
                    cancel.setOnClickListener { cancelJob(job) }
                    btnRow.addView(cancel, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    rowL.addView(btnRow, lp(10))
                }
                dlJobsBox.addView(rowL, lp(10))
            }
        }
    }

    private fun updateJobRow(job: DlJob) {
        runOnUiThread {
            val views = jobRowViews[job.id] ?: return@runOnUiThread
            views.first.text = job.label
            views.second.progress = job.pct
        }
    }

    private fun refreshDownloads() {
        refreshJobRows()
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
        when {
            currentInfo != null && (url == null || url == currentInfoUrl) -> downloadAudio()
            url != null -> fetchInfo(url, Auto.AUDIO)
            else -> toast(t("আগে গানের লিংক পেস্ট করো", "Paste a song link first"))
        }
    }

    private fun loadSearchCache() {
        if (searchCache.isNotEmpty()) return
        try {
            val raw = prefs.getString("searchCache", "") ?: ""
            for (line in raw.split("\n")) {
                if (line.isBlank()) continue
                val parts = line.split("\t")
                if (parts.size < 2) continue
                val items = parts.drop(1).mapNotNull { f ->
                    val v = f.split("|")
                    if (v.size < 5) null else SearchItem(v[0], v[1], v[2], v[3],
                        v[4].toLongOrNull() ?: -1)
                }
                if (items.isNotEmpty()) searchCache[parts[0]] = items
            }
        } catch (_: Exception) { }
    }

    private fun saveSearchCache() {
        try {
            fun clean(x: String) = x.replace("|", " ").replace("\t", " ")
                .replace("\n", " ")
            val lines = searchCache.entries.toList().takeLast(20).map { (q, items) ->
                (listOf(q) + items.take(12).map {
                    listOf(clean(it.name), it.url, it.thumb, clean(it.uploader),
                        it.duration.toString()).joinToString("|")
                }).joinToString("\t")
            }
            prefs.edit().putString("searchCache", lines.joinToString("\n")).apply()
        } catch (_: Exception) { }
    }

    /** নাম খোঁজা ফাস্ট: cache থাকলে সাথে সাথে, পেছনে নতুন ফল এনে বদলে দেয়। */
    private fun searchYouTube(query: String) {
        val gen = searchGen.incrementAndGet()
        val key = normalizeQuery(query)
        loadSearchCache()
        resultCard.visibility = View.GONE
        playlistBox.removeAllViews()
        val cached = searchCache[key]
        if (cached != null) {
            showSearchItems(cached, fromCache = true)
        } else {
            searchBox.removeAllViews()
            setStatus("🔍 " + t("খোঁজা হচ্ছে: $query …", "Searching: $query …"))
        }
        executor.execute {
            try {
                val handler = ServiceList.YouTube.searchQHFactory.fromQuery(query)
                val info = SearchInfo.getInfo(ServiceList.YouTube, handler)
                val items = info.relatedItems.filterIsInstance<StreamInfoItem>()
                    .take(12).map {
                        SearchItem(it.name, it.url,
                            it.thumbnails.maxByOrNull { t -> t.width }?.url ?: "",
                            it.uploaderName ?: "", it.duration)
                    }
                if (items.isNotEmpty()) {
                    searchCache[key] = items
                    saveSearchCache()
                }
                runOnUiThread {
                    if (gen != searchGen.get()) return@runOnUiThread
                    if (normalizeQuery(input.text.toString()) != key) return@runOnUiThread
                    if (items.isEmpty() && cached == null) {
                        setStatus(t("কিছু পাওয়া গেল না। অন্য নাম লিখে দেখো।",
                            "Nothing found. Try another name."))
                    } else if (items.isNotEmpty()) {
                        showSearchItems(items, fromCache = false)
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (gen != searchGen.get()) return@runOnUiThread
                    if (cached == null) {
                        setStatus(t("খোঁজা গেল না। ইন্টারনেট দেখো, আবার চেষ্টা করো।",
                            "Search failed. Check internet and retry.") +
                            " (${e.javaClass.simpleName})")
                    }
                }
            }
        }
    }

    private fun showSearchItems(items: List<SearchItem>, fromCache: Boolean) {
        searchBox.removeAllViews()
        setStatus(t("একটাতে চাপ দাও 👇 (${bn(items.size)}টা ফল" +
            if (fromCache) ", আগের খোঁজা থেকে)" else ")",
            "Tap one 👇 (${items.size} results" +
            if (fromCache) ", from cache)" else ")"))
        items.forEach { item -> addSearchRow(item) }
    }

    private fun addSearchRow(item: SearchItem) {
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
        col.addView(text(item.name, 14.5f, textMain, true).apply { maxLines = 2 })
        val meta = listOfNotNull(
            item.uploader.takeIf { it.isNotBlank() },
            durationText(item.duration).takeIf { it.isNotBlank() }?.let { "⏱ $it" }
        ).joinToString("  •  ")
        if (meta.isNotBlank()) col.addView(text(meta, 12.5f, muted), lp(4))
        rowL.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        searchBox.addView(rowL, lp(10))
        if (item.thumb.isNotBlank()) loadInto(img, item.thumb)
    }

    // ---------- প্লেলিস্ট ----------
    private fun fetchPlaylist(url: String) {
        setStatus(t("প্লেলিস্ট আনা হচ্ছে… একটু অপেক্ষা করো", "Fetching playlist…"))
        executor.execute {
            try {
                val info = PlaylistInfo.getInfo(url)
                val items = info.relatedItems.toMutableList()
                var page = if (info.hasNextPage()) info.nextPage else null
                var guard = 0
                while (page != null && items.size < 50 && guard < 5) {
                    guard++
                    val more = PlaylistInfo.getMoreItems(ServiceList.YouTube, url, page)
                    items.addAll(more.items)
                    page = if (more.hasNextPage()) more.nextPage else null
                }
                runOnUiThread {
                    currentPlaylist = info
                    currentPlaylistUrl = url
                    playlistItems = items.take(50)
                    showPlaylist(info)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    setStatus(t("প্লেলিস্ট আনা গেল না 😔 প্রাইভেট হলে নামানো যায় না। " +
                        "পাবলিক প্লেলিস্টের লিংক দিয়ে দেখো।",
                        "Could not fetch playlist 😔 Private playlists cannot be downloaded.") +
                        " (${e.javaClass.simpleName})")
                }
            }
        }
    }

    private fun showPlaylist(info: PlaylistInfo) {
        setStatus("")
        resultCard.visibility = View.VISIBLE
        titleView.text = "📃 " + info.name
        val total = if (info.streamCount > 0) info.streamCount else playlistItems.size.toLong()
        metaView.text = t("${bn(total.toInt())}টা ভিডিও" +
            if (total > 50) " — একবারে সর্বোচ্চ ৫০টা নামবে" else "",
            "$total videos" + if (total > 50) " — max 50 at a time" else "")
        info.thumbnails.maxByOrNull { it.width }?.url?.let {
            loadInto(thumb, it); thumb.visibility = View.VISIBLE
        }
        extraBox.visibility = View.GONE
        playlistBox.removeAllViews()
        val cardL = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(card, 16f, goldBorder)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        cardL.addView(text(t("কয়টা নামাবে? (সর্বোচ্চ ৫০)", "How many? (max 50)"),
            15f, textMain, true))
        val limitRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(10, 25, 50).forEachIndexed { i, n ->
            val sel = playlistLimit == n
            val pill = pill(bn(n) + t("টা", ""), if (sel) darkOnGold else textMain,
                if (sel) goldFill else chipBg, if (sel) 0 else goldBorder, size = 13f)
            pill.setPadding(dp(16), dp(9), dp(16), dp(9))
            pill.isClickable = true
            pill.setOnClickListener { playlistLimit = n; showPlaylist(info) }
            limitRow.addView(pill, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                .apply { if (i > 0) leftMargin = dp(10) })
        }
        cardL.addView(limitRow, lp(10))
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val allVideo = outlineBtn("🎬  " + t("সব ভিডিও নামাও", "All videos"),
            green, greenDark)
        allVideo.setOnClickListener { downloadPlaylist(audioOnly = false) }
        val allAudio = outlineBtn("🎵  " + t("সব গান নামাও", "All songs"),
            gold, goldBorder)
        allAudio.setOnClickListener { downloadPlaylist(audioOnly = true) }
        btnRow.addView(allVideo, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            .apply { rightMargin = dp(8) })
        btnRow.addView(allAudio, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        cardL.addView(btnRow, lp(12))
        cardL.addView(text(t("একে একে নামবে। ডাউনলোড পর্দা থেকে বিরতি/থামানো যাবে। " +
            "মান হোমের কার্ড থেকে বাছা থাকবে।",
            "Downloads one by one. Pause/stop from Downloads tab. " +
            "Quality from Home cards."), 12f, muted), lp(8))
        playlistItems.take(10).forEachIndexed { i, item ->
            val row = text("${bn(i + 1)}. ${item.name}", 13.5f, muted)
            row.maxLines = 1
            cardL.addView(row, lp(6))
        }
        if (playlistItems.size > 10) {
            cardL.addView(text(t("…আরো ${bn(playlistItems.size - 10)}টা",
                "…and ${playlistItems.size - 10} more"), 13f, gold), lp(6))
        }
        playlistBox.addView(cardL, lp(12))
    }

    private fun downloadPlaylist(audioOnly: Boolean) {
        val info = currentPlaylist ?: return
        val items = playlistItems.take(playlistLimit)
        if (items.isEmpty()) {
            toast(t("প্লেলিস্টে কিছু নেই", "Playlist is empty")); return
        }
        val url = currentPlaylistUrl
        enqueueJob("📃 " + info.name, url,
            info.thumbnails.maxByOrNull { it.width }?.url ?: "") { job ->
            var ok = 0; var fail = 0
            items.forEachIndexed { idx, item ->
                if (job.cancelledFlag) throw InterruptedException("cancelled")
                waitWhilePaused(job)
                job.prefix = t("${bn(idx + 1)}/${bn(items.size)} • ",
                    "${idx + 1}/${items.size} • ")
                setProgress(job, t("তথ্য আনা হচ্ছে…\n${item.name}",
                    "Fetching…\n${item.name}"),
                    (idx * 100) / items.size)
                try {
                    val streamInfo = StreamInfo.getInfo(item.url)
                    if (audioOnly) downloadAudioSync(job, streamInfo, item.url)
                    else downloadSelectedVideoSync(job, streamInfo, item.url)
                    ok++
                } catch (e: InterruptedException) {
                    throw e
                } catch (e: Exception) {
                    if (job.cancelledFlag) throw InterruptedException("cancelled")
                    fail++
                    setProgress(job, t("⚠️ এটা হলো না, পরেরটায় যাচ্ছি…\n${item.name}",
                        "⚠️ Skipped, moving to next…\n${item.name}"),
                        ((idx + 1) * 100) / items.size)
                }
            }
            job.prefix = ""
            setProgress(job, if (fail == 0)
                "✅ " + t("প্লেলিস্ট শেষ! ${bn(ok)}টাই নামলো।\n${info.name}",
                    "Playlist done! All $ok downloaded.\n${info.name}")
            else
                "⚠️ " + t("প্লেলিস্ট শেষ: ${bn(ok)}টা হলো, ${bn(fail)}টা হলো না।\n${info.name}",
                    "Playlist done: $ok ok, $fail failed.\n${info.name}"), 100)
        }
        toast(t("প্লেলিস্ট লাইনে যোগ হলো — ডাউনলোড পর্দায় দেখো",
            "Playlist queued — see Downloads tab"))
    }

    // ---------- ছবি / থাম্বনেইল / সাবটাইটেল ----------
    private fun showExtras(subtitle: Boolean, clip: Boolean, thumb: Boolean,
                           playlist: Boolean = false) {
        extraBox.visibility = View.VISIBLE
        subtitleBtn.visibility = if (subtitle) View.VISIBLE else View.GONE
        thumbBtn.visibility = if (thumb) View.VISIBLE else View.GONE
        clipBox.visibility = if (clip) View.VISIBLE else View.GONE
        playlistBtn.visibility = if (playlist) View.VISIBLE else View.GONE
    }

    private fun downloadThumbnail() {
        val info = currentInfo
        val direct = pendingDirect
        if (info == null && direct != null && isImageUrl(direct.first)) {
            downloadSingle(direct.first, direct.second, direct.third,
                t("ছবি", "Image"), direct.first)
            return
        }
        val source = currentInfoUrl.ifBlank { currentSourceUrl }
        val fallback = if (info != null) thumbUrlOf(info) else pendingThumb
        val candidates = thumbnailCandidates(source, fallback)
        if (candidates.isEmpty()) {
            toast(t("ছবি পাওয়া গেল না", "No image found")); return
        }
        val title = sanitize(info?.name ?: titleView.text.toString())
        enqueueJob("$title (ছবি)", source, fallback) { job ->
            var saved = false
            var lastError: Exception? = null
            for ((idx, candidate) in candidates.withIndex()) {
                if (job.cancelledFlag) throw InterruptedException("cancelled")
                val temp = File(cacheDir, "img_${job.id}_$idx.tmp")
                try {
                    setProgress(job, t("ছবি নামছে (সর্বোচ্চ মান খুঁজছি)…",
                        "Downloading image (best quality)…"), 10)
                    downloadToFile(job, candidate, temp, 0, 90, title, null)
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(temp.absolutePath, opts)
                    val isPlaceholder = opts.outWidth in 1..160
                    if (isPlaceholder && idx < candidates.size - 1) continue
                    if (opts.outWidth <= 0) throw Exception("not an image")
                    val ext = if (candidate.contains(".png")) "png" else "jpg"
                    val fileName = "$title thumbnail.$ext"
                    val uri = saveToDownloads(temp, fileName,
                        if (ext == "png") "image/png" else "image/jpeg")
                    finishOk(job, fileName,
                        t("ছবি ${bn(opts.outWidth)}×${bn(opts.outHeight)}",
                            "Image ${opts.outWidth}x${opts.outHeight}"),
                        temp.length(), candidate, uri, source)
                    saved = true
                    break
                } catch (e: InterruptedException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                } finally {
                    temp.delete()
                }
            }
            if (!saved) throw lastError ?: Exception("image failed")
        }
    }

    private fun downloadSubtitle() {
        val info = currentInfo
        if (info == null) {
            toast(t("আগে ভিডিওর লিংক দাও", "Paste a video link first")); return
        }
        val subs = info.subtitles.filter { it.content.isNotBlank() && it.isUrl }
        if (subs.isEmpty()) {
            setStatus(t("এই ভিডিওতে সাবটাইটেল নেই 😔 অন্য ভিডিওতে দেখো।",
                "This video has no subtitles 😔"))
            return
        }
        val choices = subs.map {
            SubChoice(it.languageTag ?: "", it.isAutoGenerated, it.format?.suffix ?: "")
        }
        val picked = subs[pickSubtitleIndex(choices)]
        val lang = (picked.languageTag ?: "sub").lowercase()
        val source = currentInfoUrl
        val title = sanitize(info.name)
        enqueueJob("$title ($lang.srt)", source, thumbUrlOf(info)) { job ->
            val temp = File(cacheDir, "sub_${job.id}.tmp")
            val srtTemp = File(cacheDir, "sub_${job.id}.srt")
            try {
                setProgress(job, t("সাবটাইটেল নামছে (${lang})…",
                    "Downloading subtitles ($lang)…"), 10)
                downloadToFile(job, picked.content, temp, 0, 80, title, null)
                val raw = temp.readText(Charsets.UTF_8)
                val srt = subtitleToSrt(raw, picked.format?.suffix ?: "")
                if (srt.isBlank()) throw Exception(
                    t("সাবটাইটেল পড়া গেল না", "Could not read subtitles"))
                srtTemp.writeText(srt, Charsets.UTF_8)
                val fileName = "$title.$lang.srt"
                val uri = saveToDownloads(srtTemp, fileName, "application/x-subrip")
                finishOk(job, fileName,
                    t("সাবটাইটেল $lang" + if (picked.isAutoGenerated) " (অটো)" else "",
                        "Subtitles $lang" + if (picked.isAutoGenerated) " (auto)" else ""),
                    srtTemp.length(), thumbUrlOf(info), uri, source)
            } finally {
                temp.delete(); srtTemp.delete()
            }
        }
    }

    private fun isImageUrl(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return listOf(".jpg", ".jpeg", ".png", ".gif", ".webp", ".bmp")
            .any { path.endsWith(it) }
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
        pendingThumb = ""
        searchBox.removeAllViews()
        playlistBox.removeAllViews()
        if (isPlaylistOnlyUrl(url)) {
            fetching = false
            fetchPlaylist(url)
            return
        }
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
            if (isImageUrl(url)) {
                pendingThumb = url
                metaView.text = t("ছবির লিংক — আসল ছবিটাই নামবে", "Image link — original image")
                loadInto(thumb, url); thumb.visibility = View.VISIBLE
                showExtras(subtitle = false, clip = false, thumb = true)
                if (auto != Auto.NONE) downloadSingle(url, name, null, t("ছবি", "Image"), url)
                else setStatus(t("ছবি নামাও চাপো, অথবা ডাউনলোড করুন চাপো",
                    "Tap Image or Download"))
            } else {
                metaView.text = t("সরাসরি ফাইলের লিংক", "Direct file link")
                extraBox.visibility = View.GONE
                if (auto != Auto.NONE) downloadSingle(url, name, null, t("ফাইল", "File"), "")
                else setStatus(t("নামাতে ডাউনলোড করুন চাপো", "Tap Download to save"))
            }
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
                val isYoutube = url.contains("youtube.") || url.contains("youtu.be")
                if (isSocial(url) || !isYoutube) trySocial(url, auto)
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
        showExtras(subtitle = true, clip = true, thumb = true,
            playlist = playlistId(currentInfoUrl) != null)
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
                        pendingThumb = image ?: ""
                        resultCard.visibility = View.VISIBLE
                        titleView.text = title
                        metaView.text = t("পাবলিক ভিডিও পাওয়া গেছে ✅", "Public video found ✅")
                        image?.let { loadInto(thumb, it); thumb.visibility = View.VISIBLE }
                        showExtras(subtitle = false, clip = false, thumb = image != null)
                        if (auto != Auto.NONE)
                            downloadSingle(video, sanitize(title) + ".mp4", "video/mp4",
                                t("ভিডিও", "Video"), image ?: "")
                        else setStatus(t("নামাতে ডাউনলোড করুন চাপো", "Tap Download to save"))
                    } else if (image != null) {
                        pendingThumb = image
                        resultCard.visibility = View.VISIBLE
                        titleView.text = title
                        metaView.text = t("ছবি পাওয়া গেছে 🖼", "Image found 🖼")
                        loadInto(thumb, image); thumb.visibility = View.VISIBLE
                        showExtras(subtitle = false, clip = false, thumb = true)
                        setStatus(t("ভিডিও পাওয়া গেল না, তবে ছবিটা নামাতে পারো — ছবি নামাও চাপো",
                            "No video, but you can download the image"))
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
        var all = (info.videoStreams + info.videoOnlyStreams)
            .filter { it.content.isNotBlank() && it.isUrl && it.height > 0 }
        // সেটিংস: "শব্দসহ সহজ" — শব্দসহ stream-ই নাও (সাধারণত ৭২০p পর্যন্ত,
        // জোড়া লাগানো লাগে না বলে দ্রুত ও নির্ভরযোগ্য)
        if (preferAudio && all.any { !it.isVideoOnly }) {
            all = all.filter { !it.isVideoOnly }
        }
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

    private fun downloadSelectedVideoSync(job: DlJob, info: StreamInfo, source: String) {
        val video = pickVideoStream(info, selectedHeight)
            ?: throw Exception(t("কোনো ভিডিও format পাওয়া গেল না",
                "No video format found"))
        val safeTitle = sanitize(info.name)
        val thumbUrl = thumbUrlOf(info)
        if (!video.isVideoOnly) {
            val ext = video.format?.suffix ?: "mp4"
            downloadSingleSync(job, video.content, "$safeTitle ${video.height}p.$ext",
                video.format?.mimeType, "${video.height}p", thumbUrl, source,
                refetch = {
                    pickVideoStream(StreamInfo.getInfo(source), selectedHeight)?.content
                })
            return
        }
        val audio = pickAudioStream(info, forMux = true)
        if (audio == null) {
            val ext = video.format?.suffix ?: "mp4"
            downloadSingleSync(job, video.content,
                "$safeTitle ${video.height}p (no audio).$ext",
                video.format?.mimeType, "${video.height}p", thumbUrl, source,
                refetch = {
                    pickVideoStream(StreamInfo.getInfo(source), selectedHeight)?.content
                })
            return
        }
        downloadMuxedSync(job, video, audio, "$safeTitle ${video.height}p.mp4",
            "${video.height}p", thumbUrl, source)
    }

    private fun downloadSelectedVideo() {
        val info = currentInfo ?: return
        val source = currentInfoUrl
        if (pickVideoStream(info, selectedHeight) == null) {
            setStatus(t("কোনো ভিডিও format পাওয়া গেল না। গানের কার্ড চেষ্টা করো।",
                "No video format found. Try the song card."))
            return
        }
        enqueueJob(info.name, source, thumbUrlOf(info)) { job ->
            downloadSelectedVideoSync(job, info, source)
        }
    }

    private fun downloadAudioSync(job: DlJob, info: StreamInfo, source: String) {
        val audio = pickAudioStream(info, forMux = false)
            ?: throw Exception(t("কোনো অডিও format পাওয়া গেল না",
                "No audio format found"))
        val ext = audio.format?.suffix ?: "m4a"
        downloadSingleSync(job, audio.content, "${sanitize(info.name)}.$ext",
            audio.format?.mimeType, "${audio.averageBitrate} kbps",
            thumbUrlOf(info), source,
            refetch = { pickAudioStream(StreamInfo.getInfo(source), forMux = false)?.content })
    }

    private fun downloadAudio() {
        val info = currentInfo ?: return
        val source = currentInfoUrl
        if (pickAudioStream(info, forMux = false) == null) {
            setStatus(t("কোনো অডিও format পাওয়া গেল না।", "No audio format found."))
            return
        }
        enqueueJob(info.name, source, thumbUrlOf(info)) { job ->
            downloadAudioSync(job, info, source)
        }
    }

    // ---------- ডাউনলোড ইঞ্জিন (লাইন + বিরতি + ফাস্ট) ----------
    private fun mb(bytes: Long): String =
        if (bytes < 1024 * 1024) "${bn((bytes / 1024).toInt())} KB"
        else String.format("%.1f MB", bytes / 1048576.0)

    private fun isWifiConnected(): Boolean {
        return try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        } catch (e: Exception) { false }
    }

    /** লাইনে যোগ করো — সেটিংসের সংখ্যা অনুযায়ী একসঙ্গে চলবে, বাকি অপেক্ষা করবে। */
    private fun enqueueJob(name: String, source: String, thumb: String,
                           work: (DlJob) -> Unit): DlJob {
        val job = DlJob(jobSeq.incrementAndGet(), name, source, thumb, work)
        job.label = t("লাইনে আছে…\n$name", "In queue…\n$name")
        synchronized(jobs) {
            jobs.add(job)
            // শেষ হওয়া পুরোনো কাজ তালিকা থেকে সরাও (ইতিহাসে থাকে)
            while (jobs.size > 30) {
                val old = jobs.firstOrNull { !it.active } ?: break
                jobs.remove(old)
            }
        }
        if (wifiOnly && !isWifiConnected()) {
            toast(t("Wi-Fi নেই — Wi-Fi এলে ডাউনলোড পর্দা থেকে আবার চালাও",
                "No Wi-Fi — resume from Downloads when on Wi-Fi"))
        } else if (activeJobCount() > queueCount) {
            toast(t("লাইনে যোগ হলো (${bn(activeJobCount())}টা)", "Added to queue"))
        }
        refreshJobRows(); updateProgressUi(); updateNavBadge()
        scheduleJobs()
        return job
    }

    private fun scheduleJobs() {
        val toStart = mutableListOf<DlJob>()
        synchronized(jobs) {
            var running = jobs.count {
                it.state == JobState.RUNNING || it.state == JobState.PAUSED }
            for (job in jobs) {
                if (job.state != JobState.QUEUED) continue
                if (wifiOnly && !isWifiConnected()) {
                    job.state = JobState.BLOCKED
                    job.label = t("⏸ Wi-Fi নেই বলে থামানো আছে\n${job.name}",
                        "⏸ Waiting for Wi-Fi\n${job.name}")
                    continue
                }
                if (running >= queueCount) break
                job.state = JobState.RUNNING
                running++
                toStart.add(job)
            }
        }
        toStart.forEach { job -> executor.execute { runJob(job) } }
        if (toStart.isNotEmpty()) { refreshJobRows(); updateProgressUi(); updateNavBadge() }
    }

    private fun runJob(job: DlJob) {
        try {
            job.work(job)
            if (job.cancelledFlag) {
                job.state = JobState.CANCELLED
                job.label = t("বাতিল করা হলো।\n${job.name}", "Cancelled.\n${job.name}")
            } else {
                job.state = JobState.DONE
                job.pct = 100
                if (!job.label.startsWith("✅") && !job.label.startsWith("⚠️")) {
                    job.label = "✅ " + t("হয়ে গেছে!\n${job.name}", "Done!\n${job.name}")
                }
            }
        } catch (e: Exception) {
            if (job.cancelledFlag || e is InterruptedException) {
                job.state = JobState.CANCELLED
                job.label = t("বাতিল করা হলো।\n${job.name}", "Cancelled.\n${job.name}")
            } else {
                job.state = JobState.FAILED
                job.label = finishErrorLabel(job, e)
            }
        } finally {
            job.calls.clear()
            runOnUiThread {
                refreshJobRows(); updateProgressUi(); updateNavBadge()
                refreshRecent(); refreshDownloads(); refreshHistory()
            }
            scheduleJobs()
        }
    }

    private fun pauseJob(job: DlJob) {
        if (job.state == JobState.RUNNING) {
            job.pausedFlag = true
            job.state = JobState.PAUSED
            job.label = "⏸ " + t("বিরতি দেওয়া আছে\n${job.name}", "Paused\n${job.name}")
            refreshJobRows(); updateProgressUi(); updateNavBadge()
        }
    }

    private fun resumeJob(job: DlJob) {
        when (job.state) {
            JobState.PAUSED -> {
                job.pausedFlag = false
                job.state = JobState.RUNNING
                job.label = t("আবার শুরু হচ্ছে…\n${job.name}", "Resuming…\n${job.name}")
            }
            JobState.BLOCKED -> {
                if (wifiOnly && !isWifiConnected()) {
                    toast(t("এখনো Wi-Fi নেই", "Still no Wi-Fi")); return
                }
                job.state = JobState.QUEUED
                job.label = t("লাইনে আছে…\n${job.name}", "In queue…\n${job.name}")
                scheduleJobs()
            }
            else -> return
        }
        refreshJobRows(); updateProgressUi(); updateNavBadge()
    }

    private fun cancelJob(job: DlJob) {
        job.cancelledFlag = true
        job.pausedFlag = false
        synchronized(job.calls) { job.calls.forEach { try { it.cancel() } catch (_: Exception) {} } }
        if (job.state == JobState.QUEUED || job.state == JobState.BLOCKED) {
            job.state = JobState.CANCELLED
            job.label = t("বাতিল করা হলো।\n${job.name}", "Cancelled.\n${job.name}")
        }
        refreshJobRows(); updateProgressUi(); updateNavBadge()
        scheduleJobs()
    }

    private fun cancelAllActive() {
        jobs.filter { it.active }.forEach { cancelJob(it) }
    }

    private fun setProgress(job: DlJob, label: String, pct: Int) {
        job.label = job.prefix + label
        job.pct = pct.coerceIn(0, 100)
        updateProgressUi()
        updateJobRow(job)
    }

    private fun progressSummary(): Pair<String, Int> {
        val active = jobs.filter { it.active }
        return when {
            active.size == 1 -> active[0].label to active[0].pct
            active.size > 1 -> {
                val running = active.count {
                    it.state == JobState.RUNNING || it.state == JobState.PAUSED }
                (t("⬇ ${bn(active.size)}টা ডাউনলোড (${bn(running)}টা চলছে, " +
                    "${bn(active.size - running)}টা লাইনে)\nবিরতি/থামাতে ডাউনলোড পর্দায় যাও",
                    "⬇ ${active.size} downloads ($running running)\nPause/stop in Downloads tab")
                    ) to active.map { it.pct }.average().toInt()
            }
            jobs.isNotEmpty() -> jobs.last().label to jobs.last().pct
            else -> "" to -1
        }
    }

    private fun updateProgressUi() {
        runOnUiThread {
            val (label, pct) = progressSummary()
            val show = jobs.isNotEmpty()
            if (::progressCard.isInitialized) {
                progressCard.visibility = if (show) View.VISIBLE else View.GONE
                progressText.text = label
                if (pct >= 0) progressBar.progress = pct
                cancelBtn.visibility = if (downloading) View.VISIBLE else View.GONE
                cancelBtn.text = if (activeJobCount() > 1)
                    "✕  " + t("সব বাতিল করো", "Cancel all")
                else "✕  " + t("বাতিল করো", "Cancel")
            }
            if (::dlProgressText.isInitialized) {
                dlProgressText.text = if (label.isBlank())
                    t("এখন কিছু নামছে না।", "Nothing downloading now.") else label
                if (pct >= 0) dlProgressBar.progress = pct
            }
            updateNavBadge()
        }
    }

    /**
     * Range chunk করে নামানো (v1.2-এর 403 ঠিক হুবহু): client-এর সঙ্গে মিলিয়ে
     * User-Agent, 403/410 হলে fresh URL এনে অন্য UA দিয়ে আবার চেষ্টা।
     * v1.3: ফাস্ট সেটিংস চালু থাকলে আগে সমান্তরাল chunk, না হলে সাধারণ পথ।
     */
    private fun downloadToFile(job: DlJob, startUrl: String, dest: File,
                               phaseFrom: Int, phaseTo: Int,
                               label: String, refetch: (() -> String?)?) {
        var url = startUrl
        val uas = StreamUa.rotation(url)
        var lastError: Exception? = null
        val speedLock = Object()
        var speedStart = System.currentTimeMillis()
        var lastUi = 0L
        val control = object : DlControl {
            override fun isCancelled() = job.cancelledFlag
            override fun isPaused() = job.pausedFlag
            override fun onCall(call: Call) { job.calls.add(call) }
            override fun onCallDone(call: Call) { job.calls.remove(call) }
            override fun onProgress(done: Long, total: Long) {
                synchronized(speedLock) {
                    val now = System.currentTimeMillis()
                    if (now - lastUi < 250 && total > 0 && done < total) return
                    lastUi = now
                    val secs = (now - speedStart) / 1000.0
                    val speed = if (secs > 0.5) (done / secs).toLong() else 0L
                    if (total > 0) {
                        val frac = done.toDouble() / total
                        val pct = phaseFrom + ((phaseTo - phaseFrom) * frac).toInt()
                        setProgress(job, t("নামছে… ${bn((frac * 100).toInt())}%  " +
                            "(${mb(done)} / ${mb(total)})" +
                            if (speed > 0) "\nগতি ${mb(speed)}/সে" else "",
                            "Downloading… ${(frac * 100).toInt()}% (${mb(done)} / ${mb(total)})"),
                            pct)
                    } else {
                        setProgress(job, t("নামছে… ${mb(done)}", "Downloading… ${mb(done)}"),
                            phaseFrom)
                    }
                }
            }
        }
        for (attempt in 0 until 4) {
            if (job.cancelledFlag) throw InterruptedException("cancelled")
            val ua = uas[minOf(attempt, uas.size - 1)]
            speedStart = System.currentTimeMillis()
            try {
                var doneFast = false
                if (fastSpeed) {
                    try {
                        doneFast = chunkDownloader.downloadParallel(
                            url, dest, ua, control, parts = 4)
                    } catch (e: InterruptedException) {
                        throw e
                    } catch (e: Exception) {
                        if (job.cancelledFlag) throw InterruptedException("cancelled")
                        setProgress(job, t("ফাস্ট পথে হলো না — সাধারণ পথে নামাচ্ছি…",
                            "Fast path failed — using normal path…"), phaseFrom)
                    }
                }
                if (!doneFast) {
                    speedStart = System.currentTimeMillis()
                    chunkDownloader.downloadSequential(url, dest, ua, control)
                }
                return
            } catch (e: HttpError) {
                lastError = e
                if (e.code != 403 && e.code != 410) throw e
                setProgress(job, t("YouTube বাধা দিল (${bn(e.code)}) — অন্য পথে আবার চেষ্টা করছি…",
                    "YouTube blocked (${e.code}) — retrying another way…"), phaseFrom)
                if (attempt < 3 && refetch != null) {
                    try { refetch()?.let { url = it } } catch (_: Exception) { }
                }
                Thread.sleep(600)
            }
        }
        throw lastError ?: Exception("download failed")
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

    private fun finishOk(job: DlJob, fileName: String, metaLabel: String,
                         sizeBytes: Long, thumbUrl: String, uri: String,
                         source: String = job.source) {
        val meta = "$metaLabel • ${mb(sizeBytes)} • " + t("সম্পন্ন", "Done")
        saveHistory(fileName, source, uri, thumbUrl, meta)
        setProgress(job, "✅ " + t("হয়ে গেছে!\nDownloads${if (saveFolder.isBlank()) "" else "/$saveFolder"}: $fileName",
            "Done!\nDownloads: $fileName"), 100)
        runOnUiThread {
            refreshRecent(); refreshDownloads(); refreshHistory()
        }
    }

    private fun finishErrorLabel(job: DlJob, e: Exception): String = when {
        job.cancelledFlag -> t("বাতিল করা হলো।", "Cancelled.")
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
    } + "\n" + job.name

    private fun downloadSingleSync(job: DlJob, url: String, fileName: String,
                                   mime: String?, metaLabel: String, thumbUrl: String,
                                   source: String,
                                   refetch: (() -> String?)? = null) {
        val temp = File(cacheDir, "dl_${job.id}_${System.currentTimeMillis()}.tmp")
        try {
            setProgress(job, t("ডাউনলোড শুরু হচ্ছে…\n$fileName", "Starting…\n$fileName"), 0)
            downloadToFile(job, url, temp, 0, 100, fileName, refetch)
            val uri = saveToDownloads(temp, fileName, mime)
            finishOk(job, fileName, metaLabel, temp.length(), thumbUrl, uri, source)
        } finally {
            temp.delete()
        }
    }

    private fun downloadSingle(url: String, fileName: String, mime: String?,
                               metaLabel: String, thumbUrl: String,
                               source: String = currentSourceUrl,
                               refetch: (() -> String?)? = null) {
        enqueueJob(fileName, source, thumbUrl) { job ->
            downloadSingleSync(job, url, fileName, mime, metaLabel, thumbUrl, source, refetch)
        }
    }

    private fun downloadMuxedSync(job: DlJob, video: VideoStream, audio: AudioStream,
                                  fileName: String, metaLabel: String,
                                  thumbUrl: String, source: String) {
        val vTemp = File(cacheDir, "v_${job.id}_${System.currentTimeMillis()}.tmp")
        val aTemp = File(cacheDir, "a_${job.id}_${System.currentTimeMillis()}.tmp")
        val mTemp = File(cacheDir, "m_${job.id}_${System.currentTimeMillis()}.mp4")
        try {
            setProgress(job, t("ভিডিও নামছে…", "Downloading video…"), 0)
            downloadToFile(job, video.content, vTemp, 0, 75, fileName, refetch = {
                pickVideoStream(StreamInfo.getInfo(source), selectedHeight)?.content
            })
            setProgress(job, t("শব্দ নামছে…", "Downloading audio…"), 75)
            downloadToFile(job, audio.content, aTemp, 75, 92, fileName, refetch = {
                pickAudioStream(StreamInfo.getInfo(source), forMux = true)?.content
            })
            waitWhilePaused(job)
            setProgress(job, t("ভিডিও + শব্দ জোড়া লাগানো হচ্ছে…", "Joining video + audio…"), 94)
            val muxed = try {
                muxMp4(job, vTemp, aTemp, mTemp); true
            } catch (e: InterruptedException) { throw e }
              catch (e: Exception) { false }
            if (muxed && mTemp.length() > 0) {
                val uri = saveToDownloads(mTemp, fileName, "video/mp4")
                finishOk(job, fileName, metaLabel, mTemp.length(), thumbUrl, uri, source)
            } else {
                val uri = saveToDownloads(vTemp, fileName, "video/mp4")
                finishOk(job, fileName, metaLabel, vTemp.length(), thumbUrl, uri, source)
                setProgress(job, t("⚠️ শব্দ জোড়া লাগানো গেল না — ভিডিওটা শব্দ ছাড়া সেভ হলো: $fileName",
                    "⚠️ Could not join audio — saved video without sound: $fileName"), 100)
            }
        } finally {
            vTemp.delete(); aTemp.delete(); mTemp.delete()
        }
    }

    private fun waitWhilePaused(job: DlJob) {
        while (job.pausedFlag && !job.cancelledFlag) Thread.sleep(250)
        if (job.cancelledFlag) throw InterruptedException("cancelled")
    }


    // ---------- অংশ কাটা / GIF / রিংটোন ----------
    /** শুরু-শেষ সময় পড়া ও যাচাই। ভুল হলে toast দিয়ে null। */
    private fun parseClipTimes(maxSec: Long, whatBn: String): Pair<Long, Long>? {
        val info = currentInfo
        if (info == null) {
            toast(t("আগে ভিডিওর লিংক দাও", "Paste a video link first")); return null
        }
        val start = parseTimeSec(clipStartInput.text.toString())
        val end = parseTimeSec(clipEndInput.text.toString())
        if (start == null || end == null || end <= start) {
            toast(t("সময় ঠিক করে লেখো — যেমন শুরু ০:৩০, শেষ ১:০০",
                "Write times like start 0:30, end 1:00"))
            return null
        }
        if (info.duration > 0 && start >= info.duration) {
            toast(t("শুরুর সময় ভিডিওর চেয়ে বড়", "Start is beyond the video"))
            return null
        }
        var realEnd = end
        if (info.duration > 0 && realEnd > info.duration) realEnd = info.duration
        if (realEnd - start > maxSec) {
            toast(t("$whatBn সর্বোচ্চ ${bn(maxSec.toInt())} সেকেন্ড — " +
                "শেষ সময় কমিয়ে ${bn((start + maxSec).toInt())} সেকেন্ড ধরা হলো",
                "Max $maxSec seconds — end trimmed"))
            realEnd = start + maxSec
        }
        return start to realEnd
    }

    /**
     * কাটার জন্য পুরো ভিডিও ফাইল আনা (শব্দসহ সহজ মান আগে — কাটা নির্ভরযোগ্য হয়)।
     * সৎ সীমা: অংশটুকু আলাদা করে নামানো যায় না (MP4-এর গঠনের জন্য),
     * তাই পুরোটা নামিয়ে ফোনেই কাটা হয়।
     */
    private fun getFullVideoFile(job: DlJob, info: StreamInfo, source: String,
                                 dest: File, maxProgressive: Int = 720) {
        val progressive = info.videoStreams
            .filter { it.content.isNotBlank() && it.isUrl && it.height > 0 }
            .sortedBy { it.height }
        val chosen = progressive.lastOrNull { it.height <= maxProgressive }
            ?: progressive.firstOrNull()
        if (chosen != null) {
            setProgress(job, t("পুরো ভিডিও নামছে (নামিয়ে অংশ কাটা হবে)…",
                "Downloading full video (then cutting)…"), 0)
            downloadToFile(job, chosen.content, dest, 0, 80, info.name, refetch = {
                StreamInfo.getInfo(source).videoStreams
                    .filter { it.height == chosen.height }
                    .firstOrNull()?.content
            })
            return
        }
        val video = pickVideoStream(info, selectedHeight)
            ?: throw Exception(t("কোনো ভিডিও format পাওয়া গেল না", "No video format"))
        val audio = pickAudioStream(info, forMux = true)
            ?: throw Exception(t("শব্দ পাওয়া গেল না", "No audio found"))
        val vTemp = File(cacheDir, "cv_${job.id}.tmp")
        val aTemp = File(cacheDir, "ca_${job.id}.tmp")
        try {
            setProgress(job, t("পুরো ভিডিও নামছে…", "Downloading full video…"), 0)
            downloadToFile(job, video.content, vTemp, 0, 60, info.name, refetch = {
                pickVideoStream(StreamInfo.getInfo(source), selectedHeight)?.content
            })
            setProgress(job, t("শব্দ নামছে…", "Downloading audio…"), 60)
            downloadToFile(job, audio.content, aTemp, 60, 75, info.name, refetch = {
                pickAudioStream(StreamInfo.getInfo(source), forMux = true)?.content
            })
            waitWhilePaused(job)
            muxMp4(job, vTemp, aTemp, dest)
        } finally {
            vTemp.delete(); aTemp.delete()
        }
    }

    private fun downloadClip() {
        val info = currentInfo ?: run {
            toast(t("আগে ভিডিওর লিংক দাও", "Paste a video link first")); return }
        val times = parseClipTimes(600, t("ভিডিও অংশ", "Clip")) ?: return
        val (start, end) = times
        val source = currentInfoUrl
        val title = sanitize(info.name)
        enqueueJob("$title (অংশ)", source, thumbUrlOf(info)) { job ->
            val full = File(cacheDir, "full_${job.id}.mp4")
            val out = File(cacheDir, "clip_${job.id}.mp4")
            try {
                getFullVideoFile(job, info, source, full)
                waitWhilePaused(job)
                setProgress(job, t("অংশ কাটা হচ্ছে…", "Cutting clip…"), 85)
                trimMp4(job, full, out, start, end)
                if (out.length() == 0L) throw Exception(
                    t("অংশ কাটা গেল না", "Could not cut clip"))
                val fileName = "$title অংশ ${start}-${end}s.mp4"
                val uri = saveToDownloads(out, fileName, "video/mp4")
                finishOk(job, fileName,
                    t("ভিডিও অংশ ${bn((end - start).toInt())} সেকেন্ড",
                        "Clip ${end - start}s"),
                    out.length(), thumbUrlOf(info), uri, source)
            } finally {
                full.delete(); out.delete()
            }
        }
    }

    /**
     * MP4 অংশ কাটা (আবার encode ছাড়া, sample কপি করে)।
     * শুরুটা কাছের keyframe থেকে আসতে পারে — কয়েক সেকেন্ড এদিক-ওদিক হতে পারে।
     */
    private fun trimMp4(job: DlJob, input: File, output: File,
                        startSec: Long, endSec: Long) {
        val startUs = startSec * 1_000_000
        val endUs = endSec * 1_000_000
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            extractor.setDataSource(input.absolutePath)
            var videoTrack = -1; var audioTrack = -1
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i)
                    .getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("video/") && videoTrack < 0) videoTrack = i
                if (mime.startsWith("audio/") && audioTrack < 0) audioTrack = i
            }
            if (videoTrack < 0 && audioTrack < 0) throw Exception("no track")
            if (videoTrack >= 0) extractor.selectTrack(videoTrack)
            if (audioTrack >= 0) extractor.selectTrack(audioTrack)
            muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val trackMap = mutableMapOf<Int, Int>()
            if (videoTrack >= 0) trackMap[videoTrack] =
                muxer.addTrack(extractor.getTrackFormat(videoTrack))
            if (audioTrack >= 0) trackMap[audioTrack] =
                muxer.addTrack(extractor.getTrackFormat(audioTrack))
            try {
                val rot = if (videoTrack >= 0) extractor.getTrackFormat(videoTrack)
                    .getInteger(MediaFormat.KEY_ROTATION) else 0
                if (rot != 0) muxer.setOrientationHint(rot)
            } catch (_: Exception) { }
            muxer.start()
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val buffer = java.nio.ByteBuffer.allocate(4 * 1024 * 1024)
            val bufferInfo = MediaCodec.BufferInfo()
            var baseUs = -1L
            var written = 0
            while (true) {
                if (job.cancelledFlag) throw InterruptedException("cancelled")
                if (job.pausedFlag) waitWhilePaused(job)
                val track = extractor.sampleTrackIndex
                if (track < 0) break
                val pts = extractor.sampleTime
                if (pts < 0) break
                if (pts > endUs && written > 0) break
                val outTrack = trackMap[track]
                if (outTrack == null) { extractor.advance(); continue }
                // শব্দ শুরুর আগেরটা বাদ; ভিডিও keyframe থেকে রাখতে হয়
                if (track == audioTrack && pts < startUs - 100_000) {
                    extractor.advance(); continue
                }
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                if (baseUs < 0) baseUs = pts
                bufferInfo.offset = 0
                bufferInfo.size = size
                bufferInfo.presentationTimeUs = maxOf(0L, pts - baseUs)
                bufferInfo.flags =
                    if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                        MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                muxer.writeSampleData(outTrack, buffer, bufferInfo)
                written++
                extractor.advance()
            }
            if (written == 0) throw Exception("nothing to cut")
            muxer.stop()
        } finally {
            try { muxer?.release() } catch (_: Exception) { }
            extractor.release()
        }
    }

    private fun downloadGif() {
        val info = currentInfo ?: run {
            toast(t("আগে ভিডিওর লিংক দাও", "Paste a video link first")); return }
        val times = parseClipTimes(10, "GIF") ?: return
        val (start, end) = times
        val source = currentInfoUrl
        val title = sanitize(info.name)
        enqueueJob("$title (GIF)", source, thumbUrlOf(info)) { job ->
            val full = File(cacheDir, "gifull_${job.id}.mp4")
            val out = File(cacheDir, "gif_${job.id}.gif")
            try {
                getFullVideoFile(job, info, source, full, maxProgressive = 480)
                waitWhilePaused(job)
                setProgress(job, t("GIF বানানো হচ্ছে…", "Making GIF…"), 82)
                makeGif(job, full, out, start, end)
                if (out.length() == 0L) throw Exception("GIF failed")
                val fileName = "$title ${start}-${end}s.gif"
                val uri = saveToDownloads(out, fileName, "image/gif")
                finishOk(job, fileName, "GIF ${bn((end - start).toInt())}s",
                    out.length(), thumbUrlOf(info), uri, source)
            } finally {
                full.delete(); out.delete()
            }
        }
    }

    private fun makeGif(job: DlJob, input: File, output: File,
                        startSec: Long, endSec: Long) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(input.absolutePath)
            val fps = 8
            val frames = ((endSec - startSec) * fps).toInt().coerceIn(1, 80)
            var writer: GifWriter? = null
            var outStream: FileOutputStream? = null
            try {
                for (i in 0 until frames) {
                    if (job.cancelledFlag) throw InterruptedException("cancelled")
                    waitWhilePaused(job)
                    val timeUs = (startSec * 1_000_000) + i * (1_000_000 / fps)
                    val frame = retriever.getFrameAtTime(timeUs,
                        MediaMetadataRetriever.OPTION_CLOSEST)
                        ?: continue
                    val width = 320
                    val height = maxOf(2, frame.height * width / frame.width)
                    val scaled = Bitmap.createScaledBitmap(frame, width, height, true)
                    if (writer == null) {
                        outStream = FileOutputStream(output)
                        writer = GifWriter(outStream, width, height, 12)
                    }
                    val pixels = IntArray(width * height)
                    scaled.getPixels(pixels, 0, width, 0, 0, width, height)
                    writer.addFrame(pixels)
                    if (scaled !== frame) scaled.recycle()
                    frame.recycle()
                    setProgress(job, t("GIF বানানো হচ্ছে… ${bn(i + 1)}/${bn(frames)}",
                        "Making GIF… ${i + 1}/$frames"),
                        82 + (i * 16 / frames))
                }
                writer?.finish()
                    ?: throw Exception(t("GIF-এর ছবি পাওয়া গেল না", "No frames for GIF"))
            } finally {
                try { outStream?.close() } catch (_: Exception) { }
            }
        } finally {
            try { retriever.release() } catch (_: Exception) { }
        }
    }

    private fun downloadRingtone() {
        val info = currentInfo ?: run {
            toast(t("আগে গানের লিংক দাও", "Paste a song link first")); return }
        val times = parseClipTimes(60, t("রিংটোন", "Ringtone")) ?: return
        val (start, end) = times
        val source = currentInfoUrl
        val title = sanitize(info.name)
        val audio = pickAudioStream(info, forMux = true)
        if (audio == null) {
            toast(t("কোনো অডিও পাওয়া গেল না", "No audio found")); return
        }
        enqueueJob("$title (রিংটোন)", source, thumbUrlOf(info)) { job ->
            val temp = File(cacheDir, "ring_${job.id}.tmp")
            val out = File(cacheDir, "ring_${job.id}.wav")
            try {
                setProgress(job, t("গান নামছে…", "Downloading song…"), 0)
                downloadToFile(job, audio.content, temp, 0, 60, title, refetch = {
                    pickAudioStream(StreamInfo.getInfo(source), forMux = true)?.content
                })
                waitWhilePaused(job)
                setProgress(job, t("রিংটোন কাটা হচ্ছে (fade সহ)…",
                    "Cutting ringtone (with fade)…"), 65)
                val (samples, sampleRate, channels) =
                    decodeAudioSegment(job, temp, start, end)
                if (samples.isEmpty()) throw Exception(
                    t("রিংটোন কাটা গেল না", "Could not cut ringtone"))
                applyFade(samples, sampleRate, channels, 0.7, 0.7)
                FileOutputStream(out).use { sink ->
                    sink.write(wavHeader(samples.size * 2, sampleRate, channels))
                    val bytes = ByteArray(samples.size * 2)
                    for ((i, sample) in samples.withIndex()) {
                        bytes[i * 2] = (sample.toInt() and 0xFF).toByte()
                        bytes[i * 2 + 1] = ((sample.toInt() shr 8) and 0xFF).toByte()
                    }
                    sink.write(bytes)
                }
                val fileName = "$title ringtone.wav"
                val uri = saveToDownloads(out, fileName, "audio/x-wav")
                finishOk(job, fileName,
                    t("রিংটোন ${bn((end - start).toInt())} সেকেন্ড",
                        "Ringtone ${end - start}s"),
                    out.length(), thumbUrlOf(info), uri, source)
                setProgress(job, "✅ " + t("রিংটোন হয়ে গেছে! ফোনের সেটিংস → শব্দ " +
                    "থেকে Downloads-এর এই ফাইলটা বেছে বসাও।\n$fileName",
                    "Ringtone done! Set it from Settings → Sound.\n$fileName"), 100)
            } finally {
                temp.delete(); out.delete()
            }
        }
    }

    /** অডিওর অংশ decode করে PCM নমুনা আনা (রিংটোনের জন্য)। */
    private fun decodeAudioSegment(job: DlJob, input: File,
                                   startSec: Long, endSec: Long):
            Triple<ShortArray, Int, Int> {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(input.absolutePath)
            var track = -1
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i)
                    .getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) { track = i; break }
            }
            if (track < 0) throw Exception("no audio track")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: "audio/mp4a-latm"
            var sampleRate = try { format.getInteger(MediaFormat.KEY_SAMPLE_RATE) }
                catch (e: Exception) { 44100 }
            var channels = try { format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }
                catch (e: Exception) { 2 }
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            extractor.seekTo(startSec * 1_000_000, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val startUs = startSec * 1_000_000
            val endUs = endSec * 1_000_000
            var samples = ShortArray(1 shl 16)
            var sampleCount = 0
            fun appendPcm(buffer: java.nio.ByteBuffer, size: Int) {
                val shorts = size / 2
                if (sampleCount + shorts > samples.size) {
                    var newSize = samples.size * 2
                    while (newSize < sampleCount + shorts) newSize *= 2
                    samples = samples.copyOf(newSize)
                }
                buffer.order(java.nio.ByteOrder.LITTLE_ENDIAN)
                val shortBuffer = buffer.asShortBuffer()
                shortBuffer.get(samples, sampleCount, minOf(shorts, shortBuffer.remaining()))
                sampleCount += shorts
            }
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (job.cancelledFlag) throw InterruptedException("cancelled")
                if (job.pausedFlag) waitWhilePaused(job)
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val inBuffer = codec.getInputBuffer(inIndex)
                        val pts = extractor.sampleTime
                        if (inBuffer == null || pts < 0 || pts > endUs) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val size = extractor.readSampleData(inBuffer, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(inIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIndex, 0, size, pts, 0)
                                extractor.advance()
                            }
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIndex >= 0 -> {
                        val outBuffer = codec.getOutputBuffer(outIndex)
                        if (outBuffer != null && info.size > 0 &&
                            info.presentationTimeUs >= startUs - 200_000) {
                            outBuffer.position(info.offset)
                            outBuffer.limit(info.offset + info.size)
                            appendPcm(outBuffer, info.size)
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            outputDone = true
                        }
                    }
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFormat = codec.outputFormat
                        try {
                            sampleRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        } catch (_: Exception) { }
                    }
                }
            }
            return Triple(samples.copyOf(sampleCount), sampleRate, channels)
        } finally {
            try { codec?.stop() } catch (_: Exception) { }
            try { codec?.release() } catch (_: Exception) { }
            extractor.release()
        }
    }

    /** avc ভিডিও + m4a অডিও → এক MP4 (MediaMuxer)। */
    private fun muxMp4(job: DlJob, videoFile: File, audioFile: File, outFile: File) {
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
                if (job.cancelledFlag) throw InterruptedException("cancelled")
                if (job.pausedFlag) waitWhilePaused(job)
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
