package com.jh.shortvideoparser

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.jh.shortvideoparser.core.Downloader
import com.jh.shortvideoparser.core.ImageLoader
import com.jh.shortvideoparser.core.Net
import com.jh.shortvideoparser.core.formatDuration
import com.jh.shortvideoparser.core.formatSizeLabel
import com.jh.shortvideoparser.model.MediaType
import com.jh.shortvideoparser.model.ParseResult
import com.jh.shortvideoparser.model.Slide
import com.jh.shortvideoparser.model.VideoPart
import com.jh.shortvideoparser.parser.ShortVideoParser
import com.jh.shortvideoparser.ui.Ui
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 从整段分享文案里认 http(s) 地址，剪贴板自动识别用 */
private val URL_IN_TEXT = Regex("https?://\\S+")

/**
 * 主界面：打开即读剪贴板并解析 → 预览 → 下载 / 复制 / 打开。
 * 图集按 3 列排，格子可点选，只存选中的。
 */
class MainActivity : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var result: ParseResult? = null
    private var busy = false
    private var lastAutoClip = ""
    /** 拿到过窗口焦点后只主动探一次剪贴板，免得每次焦点变化都来一遍 */
    private var clipProbed = false

    private lateinit var input: EditText
    private lateinit var btnParse: TextView
    private lateinit var cardResult: LinearLayout
    private lateinit var headRow: LinearLayout
    private lateinit var tvTitle: TextView
    private lateinit var tvMeta: TextView
    private lateinit var previewBox: FrameLayout
    private lateinit var previewImg: ImageView
    private lateinit var previewPlay: TextView
    private lateinit var gridBox: LinearLayout
    private lateinit var gridHead: LinearLayout
    private lateinit var tvSelectInfo: TextView
    private lateinit var btnSelectAll: TextView
    private lateinit var listBox: LinearLayout
    private lateinit var musicBox: LinearLayout
    private lateinit var btnDownload: TextView
    private lateinit var btnCopy: TextView
    private lateinit var btnOpen: TextView

    private var imageSelected = BooleanArray(0)
    private val cells = mutableListOf<FrameLayout>()
    private val masks = mutableListOf<View>()
    private val checks = mutableListOf<TextView>()

    /** 当前网格的分片：一条作品里图与视频按原顺序混排，勾选状态按这个列表的下标走 */
    private var gridItems: List<Slide> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        handleIntent(intent)
        // 冷启动别在这儿读剪贴板：窗口还没焦点，Android 10+ / MIUI 直接给 null，
        // 白挨一句「剪贴板里没有链接」。等 onWindowFocusChanged 再读。
    }

    override fun onResume() {
        super.onResume()
        // 回到前台再看一眼剪贴板，内容变了才自动解析。
        // 这里不再要求 result == null：手里已经有结果时复制了新链接，也该认。
        autoFromClip(false)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || clipProbed) return
        clipProbed = true
        autoFromClip(force = result == null && !busy)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    /* ---------------- 界面 ---------------- */

    private fun contentWidth(): Int =
        resources.displayMetrics.widthPixels - Ui.dp(this, 16f) * 2 - Ui.dp(this, 12f) * 2

    private fun buildUi() {
        val sv = ScrollView(this).apply {
            setBackgroundColor(Ui.BG)
            isFillViewport = false
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = Ui.dp(this@MainActivity, 16f)
            setPadding(p, p, p, Ui.dp(this@MainActivity, 28f))
        }
        sv.addView(
            col, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        col.addView(Ui.bold(this, "解析", 26f, Ui.TEXT))
        val sub = Ui.text(this, "抖音 / 快手 / B站　直链 · 下载", 12f, Ui.DIM)
        val subLp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        subLp.topMargin = Ui.dp(this, 4f)
        subLp.bottomMargin = Ui.dp(this, 14f)
        col.addView(sub, subLp)

        // 输入卡片
        val cardInput = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.card(this@MainActivity, Ui.CARD, 14f)
            val cp = Ui.dp(this@MainActivity, 12f)
            setPadding(cp, cp, cp, cp)
        }
        col.addView(
            cardInput, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        input = EditText(this).apply {
            hint = "粘贴分享链接或整段分享文本"
            setHintTextColor(Ui.FAINT)
            setTextColor(Ui.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
            maxLines = 4
            gravity = Gravity.TOP
            background = Ui.card(this@MainActivity, Ui.SUB, 10f)
            val ip = Ui.dp(this@MainActivity, 10f)
            setPadding(ip, ip, ip, ip)
        }
        cardInput.addView(
            input, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val rowLp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        rowLp.topMargin = Ui.dp(this, 10f)
        cardInput.addView(row, rowLp)

        row.addView(Ui.ghost(this, "读剪贴板") { autoFromClip(true) }, Ui.lpw(1f))
        row.addView(Ui.gap(this, 10f))
        btnParse = Ui.primary(this, "解析") { startParse(input.text.toString()) }
        row.addView(btnParse, Ui.lpw(1.3f))

        // 结果卡片
        cardResult = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.card(this@MainActivity, Ui.CARD, 14f)
            val cp = Ui.dp(this@MainActivity, 12f)
            setPadding(cp, cp, cp, cp)
            visibility = View.GONE
        }
        val crLp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        crLp.topMargin = Ui.dp(this, 12f)
        col.addView(cardResult, crLp)

        headRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        cardResult.addView(headRow)

        // 预览窗口 16:9
        previewBox = FrameLayout(this).apply {
            background = Ui.card(this@MainActivity, Ui.SUB, 10f)
            visibility = View.GONE
        }
        val pw = contentWidth()
        val pvLp = Ui.lp(pw, pw * 9 / 16)
        pvLp.topMargin = Ui.dp(this, 10f)
        cardResult.addView(previewBox, pvLp)

        previewImg = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        previewBox.addView(
            previewImg, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        previewPlay = Ui.text(this, "▶", 22f, 0xFFFFFFFF.toInt()).apply {
            gravity = Gravity.CENTER
            setPadding(Ui.dp(this@MainActivity, 12f), Ui.dp(this@MainActivity, 6f),
                Ui.dp(this@MainActivity, 12f), Ui.dp(this@MainActivity, 6f))
            background = Ui.pill(this@MainActivity, 0x99000000.toInt())
            visibility = View.GONE
        }
        previewBox.addView(
            previewPlay, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER }
        )
        previewBox.setOnClickListener { openResult() }

        tvTitle = Ui.bold(this, "", 16f, Ui.TEXT).apply { maxLines = 3 }
        val tLp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        tLp.topMargin = Ui.dp(this, 10f)
        cardResult.addView(tvTitle, tLp)

        tvMeta = Ui.text(this, "", 12f, Ui.DIM)
        val mLp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        mLp.topMargin = Ui.dp(this, 5f)
        cardResult.addView(tvMeta, mLp)

        // 图集：3 列 + 选择条
        gridHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        val ghLp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        ghLp.topMargin = Ui.dp(this, 12f)
        cardResult.addView(gridHead, ghLp)
        tvSelectInfo = Ui.text(this, "", 12f, Ui.DIM)
        gridHead.addView(tvSelectInfo, Ui.lpw(1f))
        btnSelectAll = Ui.ghost(this, "全不选") { toggleSelectAll() }
        btnSelectAll.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        btnSelectAll.setPadding(Ui.dp(this, 10f), Ui.dp(this, 6f),
            Ui.dp(this, 10f), Ui.dp(this, 6f))
        gridHead.addView(btnSelectAll)

        gridBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val gridLp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        gridLp.topMargin = Ui.dp(this, 8f)
        cardResult.addView(gridBox, gridLp)

        // 按钮行
        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val r2Lp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        r2Lp.topMargin = Ui.dp(this, 12f)
        cardResult.addView(row2, r2Lp)
        btnDownload = Ui.primary(this, "下载") { onDownloadClick() }
        row2.addView(btnDownload, Ui.lpw(1.4f))
        row2.addView(Ui.gap(this, 8f))
        btnCopy = Ui.ghost(this, "复制直链") { copyResult() }
        row2.addView(btnCopy, Ui.lpw(1f))
        row2.addView(Ui.gap(this, 8f))
        btnOpen = Ui.ghost(this, "打开") { openResult() }
        row2.addView(btnOpen, Ui.lpw(0.8f))

        // 音乐条（有音乐才显示）
        musicBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.card(this@MainActivity, Ui.SUB, 10f)
            val mp = Ui.dp(this@MainActivity, 10f)
            setPadding(mp, mp, mp, mp)
            visibility = View.GONE
        }
        val mbLp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        mbLp.topMargin = Ui.dp(this, 10f)
        cardResult.addView(musicBox, mbLp)

        // 多 P 列表
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        cardResult.addView(listBox)

        val where = Ui.text(this, "保存位置：${Downloader.dirLabel()}", 11f, Ui.FAINT)
        where.setPadding(0, Ui.dp(this, 12f), 0, 0)
        col.addView(where)

        setContentView(sv)
    }

    /* ---------------- 入口 ---------------- */

    private fun handleIntent(it: Intent?) {
        if (it == null) return
        val text = when (it.action) {
            Intent.ACTION_SEND -> it.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> it.dataString
            else -> null
        }
        if (!text.isNullOrBlank()) {
            lastAutoClip = text
            input.setText(text)
            startParse(text)
        }
    }

    /** 读剪贴板：有链接就填进去并解析。没焦点读不到，调用时机由外面保证 */
    private fun autoFromClip(force: Boolean) {
        if (busy) return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val raw = cm.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        if (raw.isEmpty() || !looksLikeLink(raw)) {
            if (force) Ui.toast(this, "剪贴板里没有链接")
            return
        }
        if (raw == lastAutoClip && !force) return
        lastAutoClip = raw
        input.setText(raw)
        startParse(raw)
    }

    /** 认链接：支持的站点之外，任何带 http(s) 的分享文本也先接下来交给解析器试 */
    private fun looksLikeLink(s: String): Boolean =
        s.contains("douyin.com") || s.contains("kuaishou.com") ||
                s.contains("chenzhongtech.com") || s.contains("bilibili.com") ||
                s.contains("b23.tv") || s.contains("gifshow.com") ||
                URL_IN_TEXT.containsMatchIn(s)

    /* ---------------- 解析 ---------------- */

    private fun startParse(text: String) {
        if (busy) return
        if (text.isBlank()) {
            Ui.toast(this, "先粘个链接")
            return
        }
        busy = true
        btnParse.isEnabled = false
        btnParse.text = "解析中…"
        cardResult.visibility = View.GONE

        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { ShortVideoParser.parse(text) }
            }
            busy = false
            btnParse.isEnabled = true
            btnParse.text = "解析"
            outcome.onSuccess { show(it) }
                .onFailure { Ui.toast(this@MainActivity, "解析失败：${it.message}") }
        }
    }

    private fun show(r: ParseResult) {
        if (isFinishing) return
        result = r
        cardResult.visibility = View.VISIBLE
        listBox.removeAllViews()
        gridBox.removeAllViews()
        gridHead.visibility = View.GONE
        cells.clear(); masks.clear(); checks.clear()
        gridItems = gridSlides(r)

        headRow.removeAllViews()
        headRow.addView(Ui.tag(this, platformName(r.platform), platformColor(r.platform)))
        headRow.addView(Ui.gap(this, 8f))
        headRow.addView(Ui.text(this, typeName(r), 12f, Ui.DIM))

        tvTitle.text = if (r.title.isNotEmpty()) r.title else "（无标题）"

        val meta = buildList {
            if (r.author.isNotEmpty()) add(r.author)
            if (r.quality.isNotEmpty()) add(r.quality)
            if (r.durationSec > 0) add(formatDuration(r.durationSec.toLong()))
            if (r.sizeBytes > 0) add(formatSizeLabel(r.sizeBytes))
            val imgCount = gridItems.count { !it.isVideo && it.image.isNotEmpty() }
            val liveCount = gridItems.count { it.isLive && it.video.isNotEmpty() }
            val vidCount = gridItems.count { it.isVideo && !it.isLive && it.video.isNotEmpty() }
            if (imgCount > 0) add("$imgCount 张图")
            if (vidCount > 0) add("$vidCount 段视频")
            if (liveCount > 0) add("$liveCount 个实况")
            if (r.parts.size > 1) add("${r.parts.size} P")
        }.joinToString("　·　")
        tvMeta.text = meta
        tvMeta.visibility = if (meta.isEmpty()) View.GONE else View.VISIBLE

        // ---- 预览 ----
        val cover = r.cover.ifEmpty { gridItems.firstOrNull()?.image.orEmpty() }
        if (cover.isNotEmpty()) {
            previewBox.visibility = View.VISIBLE
            previewImg.setImageBitmap(null)
            ImageLoader.load(cover, previewImg, contentWidth())
            // 混排作品也允许从预览播第一个视频分片
            val playable = r.parts.isNotEmpty() || r.url.isNotEmpty()
            previewPlay.visibility = if (playable) View.VISIBLE else View.GONE
        } else {
            previewBox.visibility = View.GONE
        }

        // ---- 内容网格（图与视频分片按原顺序）----
        if (gridItems.isNotEmpty()) {
            buildImageGrid(gridItems)
        }

        // ---- 音乐 ----
        buildMusicRow(r)

        // 有网格时数字一律由 updateSelectInfo() 出，跟「已选」「复制」同一个口径；
        // 在这儿再按 downloadTargets 覆盖一次，就会出现「已选 8」配「保存选中 (5)」那种怪事
        if (gridItems.isEmpty()) {
            val count = downloadTargets(r).size
            btnDownload.text = if (count > 1) "下载全部 ($count)" else "下载"
            btnCopy.text = "复制直链"
        }
        btnDownload.isEnabled = true

        // ---- 多 P ----
        if (r.parts.size > 1) {
            val dlp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            dlp.topMargin = Ui.dp(this, 12f)
            listBox.addView(Ui.divider(this), dlp)
            r.parts.forEach { p ->
                listBox.addView(buildPartRow(r, p))
            }
        } else if (r.platform == "bilibili") {
            val tip = Ui.text(this, "B 站直链需要 Referer，用别的下载器要手动加。", 11f, Ui.FAINT)
            val tp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            tp.topMargin = Ui.dp(this, 10f)
            listBox.addView(tip, tp)
        }
    }

    /** 音乐条：标题 + 下载按钮 */
    private fun buildMusicRow(r: ParseResult) {
        musicBox.removeAllViews()
        val m = r.music
        if (m == null || m.url.isEmpty()) {
            musicBox.visibility = View.GONE
            return
        }
        musicBox.visibility = View.VISIBLE

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        musicBox.addView(col, Ui.lpw(1f))

        val nameText = m.title.ifEmpty {
            if (r.platform == "bilibili") "视频音轨" else "原声"
        }
        val name = Ui.text(this, nameText, 13f, Ui.TEXT).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        col.addView(name)

        val sub = buildList {
            if (m.author.isNotEmpty()) add(m.author)
            if (m.tag.isNotEmpty()) add(m.tag)
        }.joinToString("　·　")
        if (sub.isNotEmpty()) {
            val by = Ui.text(this, sub, 11f, Ui.DIM).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            val lp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = Ui.dp(this@MainActivity, 2f)
            col.addView(by, lp)
        }

        musicBox.addView(Ui.gap(this, 8f))
        val btn = Ui.ghost(this, "下载音乐") {
            downloadAll(
                it as TextView,
                musicTargets(r),
                "下载音乐",
                refresher = { reparse()?.let { r2 -> musicTargets(r2) } }
            )
        }
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        btn.setPadding(Ui.dp(this, 12f), Ui.dp(this, 7f), Ui.dp(this, 12f), Ui.dp(this, 7f))
        musicBox.addView(btn)
    }

    /** 音乐下载目标；解析过期重来时也用它 */
    private fun musicTargets(r: ParseResult): List<Downloader.Target> {
        val m = r.music ?: return emptyList()
        if (m.url.isEmpty()) return emptyList()
        val base = r.title.ifBlank { "未命名" }
        val ext = m.ext.ifEmpty { Downloader.guessExt(m.url, "mp3") }
        val titlePart = m.title.ifBlank { if (r.platform == "bilibili") "音频" else "原声" }
        return listOf(
            Downloader.Target(
                name = "$base-音乐-$titlePart",
                urls = listOf(m.url) + m.backups,
                ext = ext,
                mime = Downloader.mimeOf(ext),
                referer = if (r.platform == "bilibili") "https://www.bilibili.com/" else null,
                ua = if (r.platform == "bilibili") Net.UA_AND else Net.UA_PC
            )
        )
    }

    /** 重新解析当前输入，用于直链过期后重试 */
    private fun reparse(): ParseResult? = runCatching {
        val text = input.text.toString()
        if (text.isBlank()) null else ShortVideoParser.parse(text)
    }.getOrNull()

    private fun buildPartRow(r: ParseResult, p: VideoPart): View {
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dp(this@MainActivity, 10f), 0, 0)
        }
        val name = Ui.text(this, "P${p.index}　${p.title}", 12f, Ui.DIM).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        line.addView(name, Ui.lpw(1f))
        val btn = Ui.ghost(this, "下载") {
            downloadAll(
                it as TextView,
                partTargets(r, p),
                "下载",
                refresher = { reparse()?.let { r2 -> r2.parts.firstOrNull { x -> x.index == p.index }?.let { pp -> partTargets(r2, pp) } } }
            )
        }
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        line.addView(btn)
        return line
    }

    private fun partTargets(r: ParseResult, p: VideoPart): List<Downloader.Target> {
        val base = r.title.ifBlank { "未命名" }
        return listOf(
            Downloader.Target(
                name = "${base}_P${p.index}",
                urls = listOf(p.url) + p.backups,
                ext = "mp4",
                mime = "video/mp4",
                referer = "https://www.bilibili.com/",
                ua = Net.UA_AND
            )
        )
    }

    /** 3 列方形缩略图，点一下切换选中 */
    private fun buildImageGrid(items: List<Slide>) {
        imageSelected = BooleanArray(items.size) { slideHasSource(items[it]) }
        gridHead.visibility = View.VISIBLE
        gridBox.visibility = View.VISIBLE
        updateSelectInfo()

        val gap = Ui.dp(this, 6f)
        val cell = (contentWidth() - gap * 2) / 3

        var i = 0
        while (i < items.size) {
            val rowView = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val rowLp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            if (i > 0) rowLp.topMargin = gap
            gridBox.addView(rowView, rowLp)

            for (c in 0 until 3) {
                if (i + c < items.size) {
                    rowView.addView(makeCell(items, i + c, cell), Ui.lp(cell, cell))
                } else {
                    rowView.addView(View(this), Ui.lp(cell, cell))
                }
                if (c < 2) rowView.addView(Ui.gap(this, 6f))
            }
            i += 3
        }
    }

    private fun makeCell(items: List<Slide>, index: Int, size: Int): View {
        val item = items[index]
        val cellView = FrameLayout(this).apply {
            background = Ui.card(this@MainActivity, Ui.SUB, 8f)
            clipToOutline = true
        }
        val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        cellView.addView(
            iv, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        val pic = item.image.ifEmpty { if (item.isVideo) item.video else "" }
        if (pic.isNotEmpty()) ImageLoader.load(pic, iv, size)

        val mask = View(this).apply { setBackgroundColor(0x99000000.toInt()) }
        cellView.addView(
            mask, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val check = Ui.text(this, "✓", 13f, 0xFFFFFFFF.toInt()).apply {
            gravity = Gravity.CENTER
            background = Ui.pill(this@MainActivity, Ui.ACCENT)
        }
        val cs = Ui.dp(this, 20f)
        cellView.addView(
            check, FrameLayout.LayoutParams(cs, cs).apply {
                gravity = Gravity.TOP or Gravity.END
                topMargin = Ui.dp(this@MainActivity, 5f)
                marginEnd = Ui.dp(this@MainActivity, 5f)
            }
        )

        // 视频分片：左上标身份、右下标时长，一眼看出这格点下去存的是视频不是图
        if (item.isVideo) {
            // 实况和普通视频段各自编号，别把「实况 2」排到「视频 1」后面去
            val ordinal = items.take(index + 1).count { it.isVideo && it.isLive == item.isLive }
            val kind = Ui.text(
                this,
                if (item.isLive) "实况 $ordinal" else "视频 $ordinal",
                10f, 0xFFFFFFFF.toInt()
            ).apply {
                gravity = Gravity.CENTER
                setPadding(Ui.dp(this@MainActivity, 7f), 0, Ui.dp(this@MainActivity, 7f), 0)
                background = Ui.card(
                    this@MainActivity,
                    if (item.isLive) 0xCCD29922.toInt() else 0xCC000000.toInt(),
                    6f
                )
            }
            cellView.addView(
                kind, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this@MainActivity, 20f)
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    topMargin = Ui.dp(this@MainActivity, 5f)
                    marginStart = Ui.dp(this@MainActivity, 5f)
                }
            )

            val sec = (item.durationSec + 0.5).toLong()
            val durText = if (sec > 0) "▶ ${sec}s" else "▶ 视频"
            val dur = Ui.text(this, durText, 10f, 0xFFFFAF46.toInt()).apply {
                gravity = Gravity.CENTER
                setPadding(Ui.dp(this@MainActivity, 7f), 0, Ui.dp(this@MainActivity, 7f), 0)
                background = Ui.card(this@MainActivity, 0xCC000000.toInt(), 6f)
            }
            cellView.addView(
                dur, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this@MainActivity, 20f)
                ).apply {
                    gravity = Gravity.BOTTOM or Gravity.END
                    bottomMargin = Ui.dp(this@MainActivity, 5f)
                    marginEnd = Ui.dp(this@MainActivity, 5f)
                }
            )
        }

        // 拿不到地址的格子点不动，明说到底，免得她以为勾上了却没存
        if (!slideHasSource(item)) {
            val none = Ui.text(this, "无直链", 10f, 0xFFFFFFFF.toInt()).apply {
                gravity = Gravity.CENTER
                setPadding(Ui.dp(this@MainActivity, 7f), 0, Ui.dp(this@MainActivity, 7f), 0)
                background = Ui.card(this@MainActivity, 0xB3000000.toInt(), 6f)
            }
            cellView.addView(
                none, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this@MainActivity, 20f)
                ).apply {
                    gravity = Gravity.BOTTOM or Gravity.START
                    bottomMargin = Ui.dp(this@MainActivity, 5f)
                    marginStart = Ui.dp(this@MainActivity, 5f)
                }
            )
        }

        cellView.setOnClickListener {
            if (!slideHasSource(item)) {
                Ui.toast(this, "这一条没拿到直链")
                return@setOnClickListener
            }
            imageSelected[index] = !imageSelected[index]
            applySelection(index)
            // 点一下就同步：上面的「已选」和下面的「保存 / 复制」必须跟着动
            updateSelectInfo()
        }

        cells.add(cellView); masks.add(mask); checks.add(check)
        applySelection(index)
        return cellView
    }

    private fun applySelection(index: Int) {
        val on = imageSelected.getOrNull(index) ?: true
        masks.getOrNull(index)?.visibility = if (on) View.GONE else View.VISIBLE
        checks.getOrNull(index)?.visibility = if (on) View.VISIBLE else View.GONE
        cells.getOrNull(index)?.let { c ->
            c.background = if (on) {
                GradientDrawable().apply {
                    setColor(Ui.SUB)
                    cornerRadius = Ui.dp(this@MainActivity, 8f).toFloat()
                    setStroke(Ui.dp(this@MainActivity, 2f), Ui.ACCENT)
                }
            } else {
                Ui.card(this, Ui.SUB, 8f)
            }
        }
    }

    /** 网格与下载的统一口径：有分片按分片走，没有分片（快手/B 站）退回图片列表 */
    private fun gridSlides(r: ParseResult): List<Slide> = when {
        r.slides.isNotEmpty() -> r.slides
        r.images.isNotEmpty() -> r.images.mapIndexed { i, u -> Slide(index = i, isVideo = false, image = u) }
        else -> emptyList()
    }

    /** 分片到底能不能落地：视频段得有视频，图片段得有图 */
    private fun slideHasSource(s: Slide) =
        if (s.isVideo) s.video.isNotEmpty() else s.image.isNotEmpty()

    /** 网格勾选、保存数、复制数共用一个口径：勾了，而且真拿得到地址 */
    private fun selectedSlides(): List<Slide> =
        gridItems.filterIndexed { i, s -> imageSelected.getOrNull(i) == true && slideHasSource(s) }

    private fun updateSelectInfo() {
        val usable = gridItems.count { slideHasSource(it) }
        val picked = selectedSlides().size
        val liveCount = gridItems.count { it.isLive }
        val vidCount = gridItems.count { it.isVideo && !it.isLive }
        val label = when {
            liveCount > 0 && vidCount > 0 -> "内容 ${gridItems.size} 项（含 $vidCount 段视频、$liveCount 个实况）"
            liveCount > 0 -> "实况图片 ${gridItems.size} 项（$liveCount 个实况）"
            vidCount > 0 -> "内容 ${gridItems.size} 项（含 $vidCount 段视频）"
            else -> "图集 ${gridItems.size} 张"
        }
        tvSelectInfo.text = "$label · 已选 $picked"
        btnSelectAll.text = if (picked in 1..usable) "全不选" else "全选"
        btnDownload.text = "保存选中 ($picked)"
        btnCopy.text = "复制直链 ($picked)"
    }

    private fun toggleSelectAll() {
        // 没拿到直链的格子不参与，免得数字跟实际能存的对不上
        val usable = gridItems.indices.filter { slideHasSource(gridItems[it]) }
        val allOn = usable.isNotEmpty() && usable.all { imageSelected.getOrElse(it) { false } }
        for (i in usable) imageSelected[i] = !allOn
        for (i in imageSelected.indices) applySelection(i)
        updateSelectInfo()
    }

    /* ---------------- 下载 ---------------- */

    private fun downloadTargets(r: ParseResult): List<Downloader.Target> {
        val out = mutableListOf<Downloader.Target>()
        val base = r.title.ifBlank { "未命名" }
        val referer = if (r.platform == "bilibili") "https://www.bilibili.com/" else null

        if (r.parts.size > 1) {
            r.parts.forEach { p ->
                out.add(
                    Downloader.Target(
                        name = "${base}_P${p.index}",
                        urls = listOf(p.url) + p.backups,
                        ext = "mp4",
                        mime = "video/mp4",
                        referer = referer,
                        ua = if (r.platform == "bilibili") Net.UA_AND else Net.UA_PC
                    )
                )
            }
            return out
        }

        val items = gridSlides(r)
        when {
            items.isNotEmpty() -> {
                var imgNo = 0
                var vidNo = 0
                var liveNo = 0
                items.forEachIndexed { i, s ->
                    if (imageSelected.getOrNull(i) != true) return@forEachIndexed
                    // 跟格子上的统计同一个口径：没地址的跳过，别拿视频封面冒充图片偷偷存
                    if (!slideHasSource(s)) return@forEachIndexed
                    if (s.isVideo) {
                        val tag = if (s.isLive) "实况${++liveNo}" else "视频${++vidNo}"
                        out.add(
                            Downloader.Target(
                                name = if (items.size > 1) "${base}_$tag" else base,
                                urls = listOf(s.video) + s.videoBackups,
                                ext = "mp4",
                                mime = "video/mp4",
                                referer = referer,
                                ua = if (r.platform == "bilibili") Net.UA_AND else Net.UA_PC
                            )
                        )
                    } else {
                        imgNo++
                        val ext = Downloader.guessExt(s.image, "jpg")
                        out.add(
                            Downloader.Target(
                                name = if (items.size > 1) "${base}_${imgNo}" else base,
                                urls = listOf(s.image),
                                ext = ext,
                                mime = Downloader.mimeOf(ext)
                            )
                        )
                    }
                }
            }

            r.url.isNotEmpty() -> {
                val ext = Downloader.guessExt(r.url, "mp4")
                out.add(
                    Downloader.Target(
                        name = base,
                        urls = listOf(r.url) + r.backupUrls,
                        ext = ext,
                        mime = Downloader.mimeOf(ext),
                        referer = referer,
                        ua = if (r.platform == "bilibili") Net.UA_AND else Net.UA_PC
                    )
                )
            }
        }
        return out
    }

    private fun onDownloadClick() {
        val r = result ?: return
        val list = downloadTargets(r)
        if (list.isEmpty()) {
            Ui.toast(this, if (gridSlides(r).isNotEmpty()) "还没勾选要存的内容" else "没有可下载的内容")
            return
        }
        downloadAll(btnDownload, list, btnDownload.text.toString(), refresher = { reparse()?.let { downloadTargets(it) } })
    }

    private fun downloadAll(
        btn: TextView,
        list: List<Downloader.Target>,
        label: String,
        refresher: (() -> List<Downloader.Target>?)? = null
    ) {
        if (!ensureStoragePermission()) return
        if (!btn.isEnabled) return
        btn.isEnabled = false

        scope.launch {
            var (failed, lastPath, lastWhy) = runPass(btn, list)

            // 全挂了：多半是直链签名过期，重新解析一次再试
            if (failed == list.size && refresher != null) {
                btn.text = "链接过期，重新解析…"
                val fresh = withContext(Dispatchers.IO) { runCatching { refresher() }.getOrNull() }
                if (!fresh.isNullOrEmpty()) {
                    val again = runPass(btn, fresh)
                    // 换来的算成功；只在彻底没救时才报错
                    if (again.first < fresh.size) {
                        failed = 0
                        lastPath = again.second.ifEmpty { lastPath }
                        lastWhy = again.third
                    } else {
                        failed = list.size
                        lastWhy = again.third.ifEmpty { lastWhy }
                    }
                }
            }

            btn.isEnabled = true
            btn.text = label
            if (gridItems.isNotEmpty()) updateSelectInfo()
            when {
                failed == 0 -> Ui.toast(this@MainActivity, "已保存到 $lastPath")
                failed >= list.size -> {
                    val why = lastWhy.ifEmpty { Downloader.lastError.ifEmpty { "网络或链接过期" } }
                    Ui.toast(this@MainActivity, "下载失败：$why")
                }
                else -> Ui.toast(this@MainActivity, "有 $failed 个没下成功，其他已保存")
            }
        }
    }

    /** 跑一轮；返回 (失败数, 最后一个保存位置, 最后一条错误) */
    private suspend fun runPass(
        btn: TextView,
        list: List<Downloader.Target>
    ): Triple<Int, String, String> {
        var index = 0
        var failed = 0
        var lastPath = ""
        var lastWhy = ""
        for (t in list) {
            index++
            val prefix = if (list.size > 1) "($index/${list.size}) " else ""
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    Downloader.fetch(this@MainActivity, t) { done, total ->
                        runOnUiThread {
                            val pct = if (total > 0) (done * 100 / total).toInt() else -1
                            btn.text = if (pct in 0..100) {
                                "$prefix$pct%　${formatSizeLabel(done)}"
                            } else {
                                "$prefix${formatSizeLabel(done)}"
                            }
                        }
                    }
                }
            }
            ok.onSuccess { lastPath = it }.onFailure {
                failed++
                lastWhy = it.message ?: it.javaClass.simpleName
            }
        }
        return Triple(failed, lastPath, lastWhy)
    }

    private fun ensureStoragePermission(): Boolean {
        if (Build.VERSION.SDK_INT >= 29) return true
        if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
        ) return true
        requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
        return false
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            Ui.toast(this, "权限给好了，再点一次下载")
        }
    }

    /* ---------------- 复制 / 打开 ---------------- */

    private fun copyResult() {
        val r = result ?: run { Ui.toast(this, "请先解析"); return }
        val grid = gridSlides(r)
        // 跟「保存选中」完全一致：勾了哪几条就复制哪几条，按原顺序逐行
        val lines = when {
            r.parts.size > 1 -> r.parts.map { it.url }
            grid.isNotEmpty() -> selectedSlides().map { if (it.isVideo) it.video else it.image }
            r.url.isNotEmpty() -> listOf(r.url)
            r.parts.isNotEmpty() -> r.parts.map { it.url }
            else -> emptyList()
        }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) {
            Ui.toast(this, if (grid.isNotEmpty() && r.parts.size <= 1) "还没勾选要复制的内容" else "没有可复制的直链")
            return
        }
        val text = lines.joinToString("\n")
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("解析直链", text))
        // 这是人家自己写进去的，回前台时别把它当成新链接又解析一遍
        lastAutoClip = text
        Ui.toast(this, if (lines.size > 1) "已复制 ${lines.size} 条直链" else "已复制直链")
    }

    private fun openResult() {
        val r = result ?: return
        val items = gridSlides(r)
        val url = r.url.ifEmpty {
            val picked = selectedSlides()
            // 先看勾中的：选中的是视频就开视频，只有图片就开图片，都没选再退回全量
            picked.firstOrNull { it.isVideo && it.video.isNotEmpty() }?.video
                ?: picked.firstOrNull { it.image.isNotEmpty() }?.image
                ?: items.firstOrNull { it.isVideo && it.video.isNotEmpty() }?.video
                ?: r.parts.firstOrNull()?.url
                ?: items.firstOrNull()?.image.orEmpty()
        }
        if (url.isEmpty()) {
            if (items.isNotEmpty()) return
            Ui.toast(this, "没有可打开的直链")
            return
        }
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Ui.toast(this, "没有能打开这个链接的应用") }
    }

    /* ---------------- 杂项 ---------------- */

    private fun platformName(p: String) = when (p) {
        "douyin" -> "抖音"
        "kuaishou" -> "快手"
        "bilibili" -> "B站"
        else -> p
    }

    private fun platformColor(p: String) = when (p) {
        "douyin" -> Ui.DOUYIN
        "kuaishou" -> Ui.KUAISHOU
        "bilibili" -> Ui.BILI
        else -> Ui.ACCENT
    }

    private fun typeName(r: ParseResult): String = when (r.type) {
        MediaType.VIDEO -> "视频"
        MediaType.IMAGE -> "图集"
        MediaType.LIVE_PHOTO -> "实况图片"
        // 全是视频分片、一个实况都没有，这种不是实况，别再叫「实况」
        MediaType.LIVE -> "视频合集"
        MediaType.MIXED -> "图文混排"
        else -> if (r.parts.size > 1) "多 P" else "未知"
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
