package com.jh.shortvideoparser.parser

import android.net.Uri
import com.jh.shortvideoparser.core.*
import com.jh.shortvideoparser.model.*
import org.json.JSONArray
import org.json.JSONObject

/**
 * 抖音解析（移植自 DouyinParser.php，2026/10/19 版逻辑）
 * 免 Cookie 详情接口（视频/图集/实况/图文混排通用）+ vid 302 原画直链解析。
 *
 * 2026-12-05 起按「有序分片」建模一条作品：
 * 图文作品（aweme_type=68）的 images[] 里，一张图可以挂 video 节点（结构与作品级 video 一致，
 * 同样有 bit_rate 多档）：clip_type=4 是混排插进去的视频，clip_type=5（带 live_photo_type）
 * 是实况图片；另有少数作品 images 与作品级正片视频同时存在。纯图集的作品级 video 只剩封面，
 * play_addr.uri 会指向一条 mp3 占位，必须识别并跳过。
 * 实况图片按 1.2 的口径拆成「静态图片 + 视频」两个分片，各勾各的。
 */
class DouyinParser {

    companion object {
        /** 详情接口：免 Cookie、免签名 */
        private const val DETAIL_ENDPOINT = "https://api.amemv.com/aweme/v1/aweme/detail/"

        /** 原画播放地址模板：传入 vid 拼接后 302 即为原画直链 */
        private const val ORIGINAL_PLAY_ENDPOINT = "https://aweme.snssdk.com/aweme/v1/play/"

        /** 批量转换 vid 的单次上限，超出的 vid 回退拼接地址 */
        private const val VID_RESOLVE_MAX_COUNT = 30

        private val AWEME_ID_RE = Regex("^[1-9][0-9]{15,19}$")

        /** 音频占位/纯音频特征，用来识破「假视频节点」 */
        private val AUDIO_HINT_RE = Regex("\\.(mp3|m4a|aac|wav)([?#/]|$)|audio", RegexOption.IGNORE_CASE)
    }

    /** 主解析入口 */
    fun parse(input: String): ParseResult {
        var url = extractShareUrl(input) ?: throw ParserException("未在文本中识别到有效链接")

        // 短链或无 ID 的链接先跟随重定向拿真实地址
        val host = runCatching { Uri.parse(url).host?.lowercase() }.getOrNull().orEmpty()
        if (host == "v.douyin.com" || !host.contains("douyin.com") || extractAwemeId(url) == null) {
            url = resolveRedirect(url)
        }

        val awemeId = extractAwemeId(url) ?: throw ParserException("链接格式错误，无法提取作品 ID")
        val detail = fetchDetail(awemeId)
        return formatData(detail, awemeId)
    }

    /** 跟随重定向：优先取第一个能提取作品 ID 的 Location，否则取第一跳 */
    private fun resolveRedirect(url: String): String {
        val chain = Http.redirectChain(url, Http.DESKTOP_UA, 5)
        return chain.firstOrNull { extractAwemeId(it) != null } ?: chain.firstOrNull() ?: url
    }

    /** 提取作品 ID：先查常见查询参数，再取路径末段（去 .html 后缀） */
    private fun extractAwemeId(url: String): String? {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return null
        for (key in listOf("vid", "id", "modal_id", "v", "s", "pid")) {
            val v = runCatching { uri.getQueryParameter(key) }.getOrNull()
            if (!v.isNullOrEmpty()) return v
        }
        val last = uri.pathSegments?.filter { it.isNotEmpty() }?.lastOrNull() ?: return null
        return last.removeSuffix(".html").ifEmpty { null }
    }

    /** 免 Cookie 详情接口：无签名、无游客 Cookie 依赖 */
    private fun fetchDetail(awemeId: String): JSONObject {
        if (!AWEME_ID_RE.matches(awemeId)) {
            throw ParserException("请输入作品 aweme_id，而不是合集 mix_id")
        }
        val query = "aweme_id=$awemeId&aid=6383&device_platform=web&version_code=190500&version_name=19.5.0"
        val raw = Http.get(
            "$DETAIL_ENDPOINT?$query",
            Http.MOBILE_UA,
            mapOf("Accept" to "application/json, text/plain, */*")
        ) ?: throw ParserException("详情请求失败")

        val json = runCatching { JSONObject(raw) }.getOrNull()
            ?: throw ParserException("详情接口返回非 JSON")
        if (!json.has("status_code")) throw ParserException("详情接口缺少有效 status_code")
        val status = json.optInt("status_code", -1)
        if (status != 0) throw ParserException("详情接口 status_code=$status")

        val detail = json.obj("aweme_detail")
        if (detail == null || detail.length() == 0) {
            throw ParserException("详情接口未返回 aweme_detail（不能据此断言作品已删除）")
        }
        if (detail.str("aweme_id") != awemeId) throw ParserException("详情接口返回的作品 ID 不匹配")
        return detail
    }

    /** 格式化 aweme_detail 为统一结果 */
    private fun formatData(detail: JSONObject, fallbackVideoId: String): ParseResult {
        val title = detail.str("desc")
        val authorNode = detail.obj("author")
        val musicNode = detail.obj("music")
        val musicPlayUrl = musicNode.obj("play_url").arr("url_list").firstStr()
        val musicCoverNode = musicNode.obj("cover_thumb") ?: musicNode.obj("cover_thumb_medium")
        val music = MusicInfo(
            title = musicNode.str("title").ifEmpty { musicNode.str("music_name") },
            author = musicNode.str("author").ifEmpty { musicNode.str("owner_nickname") },
            url = toHttps(musicPlayUrl).orEmpty(),
            cover = toHttps(musicCoverNode.arr("url_list").firstStr()).orEmpty()
        )

        // 契约要求秒：抖音原始 duration 为毫秒，>=1000 视为毫秒归一为秒
        var duration = toSeconds(detail.obj("video").dbl("duration"))

        val createTime = normalizeCreateTime(
            detail.long("create_time").takeIf { it > 0 } ?: detail.long("createTime")
        )

        val cover = toHttps(pickCover(detail)).orEmpty()

        var imageArr = detail.arr("images")
        if (imageArr.len() == 0) imageArr = detail.arr("image_list")
        val imageList = imageArr.toList()
        val topVideo = detail.obj("video")
        val topVideoReal = hasRealVideo(topVideo)

        val images = mutableListOf<String>()
        val livePhotos = mutableListOf<LivePhoto>()
        val slides = mutableListOf<Slide>()
        var type = MediaType.UNKNOWN
        var mainUrl = ""
        var quality = ""
        var sizeBytes = 0L
        var backups = emptyList<String>()

        if (imageList.isEmpty()) {
            // ===== 纯视频作品：节点看着再空也照老路解析一遍，兜底都在 pickFromVideo 里 =====
            type = MediaType.VIDEO
            val resolved = resolveVideo(topVideo, emptyMap())
            mainUrl = resolved.url
            backups = resolved.backups
            quality = resolved.quality
            sizeBytes = resolved.sizeBytes
            if (mainUrl.isNotEmpty()) {
                slides.add(
                    Slide(
                        index = 0, isVideo = true, image = cover, video = mainUrl,
                        videoBackups = backups, durationSec = duration ?: 0.0,
                        sizeBytes = sizeBytes, quality = quality
                    )
                )
            }
        } else {
            // ===== 图集 / 实况 / 图与视频混排 =====
            // 先把所有真视频节点的 vid 一次性批量转原画，超上限的由 resolveVideo 单个回退
            val videoNodes = mutableListOf<JSONObject>()
            if (topVideoReal) topVideo?.let { videoNodes.add(it) }
            for (img in imageList) img.obj("video")?.let { if (hasRealVideo(it)) videoNodes.add(it) }
            val vidMap = resolveVidBatch(videoNodes.mapNotNull { extractVid(it) })

            var nextIndex = 0

            // 少数作品图集与作品级正片视频同时存在，正片当第 0 片排在最前
            if (topVideoReal) {
                val resolved = resolveVideo(topVideo, vidMap)
                if (resolved.url.isNotEmpty()) {
                    mainUrl = resolved.url
                    backups = resolved.backups
                    quality = resolved.quality
                    sizeBytes = resolved.sizeBytes
                }
                slides.add(
                    Slide(
                        index = nextIndex++, isVideo = true, image = cover, video = resolved.url,
                        videoBackups = resolved.backups, durationSec = duration ?: 0.0,
                        sizeBytes = resolved.sizeBytes, quality = resolved.quality
                    )
                )
            }

            for (img in imageList) {
                val imgUrl = pickImageListItemUrl(img)
                if (!imgUrl.isNullOrEmpty()) images.add(imgUrl)

                val videoNode = img.obj("video")
                if (!hasRealVideo(videoNode)) {
                    slides.add(Slide(index = nextIndex++, isVideo = false, image = imgUrl.orEmpty()))
                    continue
                }

                val resolved = resolveVideo(videoNode, vidMap)
                val slideDur = toSeconds(videoNode.dbl("duration")) ?: 0.0
                // 实况图片：服务端没有任何实况封装（静帧 jpg 无 XMP/MPF，那段 qt 视频也没有
                // contentIdentifier），落成文件就是两张互不相干的东西，所以拆成两格各勾各的
                val isLive = isLivePhoto(img)
                if (isLive) {
                    slides.add(Slide(index = nextIndex++, isVideo = false, image = imgUrl.orEmpty()))
                }
                slides.add(
                    Slide(
                        index = nextIndex++, isVideo = true, image = imgUrl.orEmpty(),
                        video = resolved.url, videoBackups = resolved.backups,
                        durationSec = slideDur, sizeBytes = resolved.sizeBytes, quality = resolved.quality,
                        isLive = isLive
                    )
                )
                if (!imgUrl.isNullOrEmpty() && resolved.url.isNotEmpty()) {
                    livePhotos.add(LivePhoto(imgUrl, resolved.url))
                }
                if (mainUrl.isEmpty() && resolved.url.isNotEmpty()) {
                    mainUrl = resolved.url
                    backups = resolved.backups
                    quality = resolved.quality
                    sizeBytes = resolved.sizeBytes
                }
            }

            val videoSlideCount = slides.count { it.isVideo }
            val playableSlideCount = slides.count { it.isVideo && it.video.isNotEmpty() }
            val liveCount = slides.count { it.isLive }
            type = when {
                playableSlideCount == 0 -> MediaType.IMAGE
                // 只有实况、没挂作品级正片视频的，整条按「实况图片」报
                liveCount > 0 && !topVideoReal -> MediaType.LIVE_PHOTO
                videoSlideCount == slides.size -> MediaType.LIVE
                else -> MediaType.MIXED
            }

            // 图集的时长取各分片之和：作品级 duration 在图文作品里常年是 0
            val slideTotal = slides.sumOf { it.durationSec }
            if (slideTotal > 0) duration = Math.round(slideTotal * 100) / 100.0
        }

        return ParseResult(
            platform = "douyin",
            type = type,
            title = title,
            author = authorNode.str("nickname"),
            avatar = authorNode.obj("avatar_thumb").arr("url_list").firstStr(),
            cover = cover,
            url = mainUrl,
            backupUrls = backups,
            images = images,
            livePhotos = livePhotos,
            slides = slides,
            music = music,
            quality = quality,
            durationSec = duration ?: 0.0,
            sizeBytes = sizeBytes,
            createTime = createTime
        )
    }

    /** 毫秒归一为秒（保留两位），已是秒的原样返回 */
    private fun toSeconds(ms: Double?): Double? {
        if (ms == null || ms <= 0) return null
        return if (ms >= 1000) Math.round(ms / 1000 * 100) / 100.0 else ms
    }

    /**
     * 是否为真视频节点。
     * 纯图集的作品级 video 只剩封面 + 一条 mp3 占位（duration=0、uri 是音频 URL），
     * 判成视频会拼出 `play/?video_id=https://...mp3` 这种垃圾地址，必须先识破。
     */
    private fun hasRealVideo(video: JSONObject?): Boolean {
        if (video == null || video.length() == 0) return false
        if (extractVid(video) != null) return true
        if ((video.dbl("duration") ?: 0.0) > 0) return true
        return collectAllVideoUrls(video).any { !AUDIO_HINT_RE.containsMatchIn(it) }
    }

    /** 解析后的可用直链集合 */
    private data class ResolvedVideo(val url: String, val backups: List<String>, val quality: String, val sizeBytes: Long)

    /**
     * 这张图是不是实况图片：抖音的标记是 clip_type=5，另外带 live_photo_type（实测为 1）。
     * clip_type=4 那种是混排里插的普通视频段，不算实况，别混为一谈。
     */
    private fun isLivePhoto(img: JSONObject): Boolean {
        val clip = (img.dbl("clip_type") ?: img.dbl("clipType"))?.toInt() ?: 0
        val live = (img.dbl("live_photo_type") ?: img.dbl("livePhotoType"))?.toInt() ?: 0
        return clip == 5 || live > 0
    }

    /**
     * 把一个 video 节点（作品级或 images[].video 均可）解析成直链：
     * 最高码率档 → playwm 去水印 → vid 302 原画优先，原画失败回退档位地址。
     */
    private fun resolveVideo(video: JSONObject?, vidMap: Map<String, String>): ResolvedVideo {
        val pick = pickFromVideo(video)
        var main = pick.url
        if (!main.isNullOrEmpty()) main = toHttps(main.replace("playwm", "play"))
        val backupList = pick.backup.toMutableList()
        var gearLabel = pick.gearName

        val vid = extractVid(video)
        val resolvedOriginal = if (vid.isNullOrEmpty()) {
            null
        } else {
            vidMap[vid] ?: resolveOriginalVideoUrl(vid)
        }
        if (!resolvedOriginal.isNullOrEmpty()) {
            if (!main.isNullOrEmpty() && main != resolvedOriginal) backupList.add(0, main)
            main = resolvedOriginal
            gearLabel = "original"
        }

        main = ensureVideoMimeType(main.orEmpty())
        val deduped = backupList.mapNotNull { candidate ->
            val converted = ensureVideoMimeType(toHttps(candidate.replace("playwm", "play")).orEmpty())
            if (converted.isNotEmpty() && converted != main) converted else null
        }.distinct()

        val size = if (main.isNotEmpty()) Http.probeVideoSize(main) else 0L
        return ResolvedVideo(main, deduped, gearLabel, size)
    }

    /** 图集单图取 URL：urlList[0] → url_list[0] → url_list 末位兜底 */
    private fun pickImageListItemUrl(img: JSONObject): String? {
        val camel = img.arr("urlList").strAt(0)
        if (camel.isNotEmpty()) return toHttps(camel)
        val snake = img.arr("url_list")
        if (snake.len() > 0) {
            val first = snake.strAt(0)
            if (first.isNotEmpty()) return toHttps(first)
            val last = snake.strAt(snake.len() - 1)
            if (last.isNotEmpty()) return toHttps(last)
        }
        return null
    }

    private data class VideoPick(val url: String?, val backup: List<String>, val gearName: String)

    /**
     * 从任意 video 节点挑最高画质：bit_rate/bitRateList 按码率降序逐档收集地址，
     * v3-web 优先、v26-web 换域名；档位缺失时兜底 playApi → 节点内其余地址 → 原画拼接。
     */
    private fun pickFromVideo(video: JSONObject?): VideoPick {
        if (video == null) return VideoPick(null, emptyList(), "")

        var bitRateList = video.arr("bitRateList").toList()
        if (bitRateList.isEmpty()) bitRateList = video.arr("bit_rate").toList()

        var url: String? = null
        var gearName = ""
        val backup = mutableListOf<String>()

        if (bitRateList.isNotEmpty()) {
            val sorted = bitRateList.sortedByDescending {
                it.dbl("bitRate") ?: it.dbl("bit_rate") ?: 0.0
            }
            for (rateItem in sorted) {
                val candidates = collectPlayUrlCandidates(rateItem).filterNot { AUDIO_HINT_RE.containsMatchIn(it) }
                if (candidates.isEmpty()) continue

                var v3: String? = null
                var v26: String? = null
                for (c in candidates) {
                    if (c.contains("v3-web")) { v3 = c; break }
                    if (v26 == null && c.contains("v26-web")) v26 = c
                }
                val currentBest = v3 ?: v26?.let { replacePlayHost(it) } ?: candidates[0]

                if (url == null) {
                    url = currentBest
                    gearName = rateItem.str("gearName").ifEmpty { rateItem.str("gear_name") }
                }
                for (c0 in candidates) {
                    val c = if (c0.contains("v26-web")) replacePlayHost(c0) else c0
                    if (c != url && c !in backup) backup.add(c)
                }
                if (backup.isNotEmpty()) break
            }
        }

        // 码率列表缺失或全被过滤时的兜底：playApi → 原画拼接 → 节点内其余地址
        if (url == null) {
            val playApi = video.str("playApi").ifEmpty {
                video.obj("play_addr").arr("url_list").firstStr()
            }
            val vid = extractVid(video)
            url = when {
                playApi.isNotEmpty() && !AUDIO_HINT_RE.containsMatchIn(playApi) -> playApi.replace("playwm", "play")
                vid != null -> buildOriginalPlayUrl(vid)
                else -> collectAllVideoUrls(video).firstOrNull { !AUDIO_HINT_RE.containsMatchIn(it) }
            }

            for (candidate in collectAllVideoUrls(video)) {
                if (AUDIO_HINT_RE.containsMatchIn(candidate)) continue
                val converted = candidate.replace("playwm", "play")
                if (converted.isNotEmpty() && converted != url && converted !in backup) backup.add(converted)
            }
        }
        return VideoPick(url, backup, gearName)
    }

    /** 从一个码率档位条目收集播放地址候选（playAddr[].src 与 play_addr.url_list 双风格兼容） */
    private fun collectPlayUrlCandidates(rateItem: JSONObject): List<String> {
        val fromPlayAddr = rateItem.arr("playAddr").toList().map { it.str("src") }.filter { it.isNotEmpty() }
        if (fromPlayAddr.isNotEmpty()) return fromPlayAddr
        val urlList = rateItem.obj("play_addr").arr("url_list")
        return (0 until urlList.len()).map { urlList.strAt(it) }.filter { it.isNotEmpty() }
    }

    /** 节点内能找到的全部播放地址：作品级、各档位、download_addr 全捞，用于兜底与识别假视频节点 */
    private fun collectAllVideoUrls(video: JSONObject?): List<String> {
        if (video == null) return emptyList()
        val out = LinkedHashSet<String>()
        video.str("playApi").ifEmpty { null }?.let { out.add(it) }
        out.addAll(video.obj("play_addr").strList("url_list"))
        out.addAll(video.obj("download_addr").strList("url_list"))
        out.addAll(video.obj("download_no_watermark_addr").strList("url_list"))
        for (item in video.arr("playAddr").toList()) item.str("src").ifEmpty { null }?.let { out.add(it) }
        for (key in listOf("bit_rate", "bitRateList")) {
            for (item in video.arr(key).toList()) out.addAll(collectPlayUrlCandidates(item))
        }
        out.addAll(video.strList("url_list"))
        return out.filter { it.isNotEmpty() }
    }

    /** 提取封面：originCover → cover → detail.cover → dynamicCover → 图集首图（多风格兼容） */
    private fun pickCover(detail: JSONObject): String? {
        val video = detail.obj("video")
        if (video != null) {
            video.obj("originCover").arr("urlList").firstStr().ifEmpty { null }?.let { return it }
            video.obj("origin_cover").arr("url_list").firstStr().ifEmpty { null }?.let { return it }
            video.str("originCover").ifEmpty { null }?.let { return it }
            video.arr("originCoverUrlList").firstStr().ifEmpty { null }?.let { return it }
            val cover = video.obj("cover")
            if (cover != null) {
                cover.arr("urlList").firstStr().ifEmpty { cover.arr("url_list").firstStr() }
                    .ifEmpty { null }?.let { return it }
            }
            video.str("cover").ifEmpty { null }?.let { return it }
        }
        detail.obj("cover").arr("url_list").firstStr().ifEmpty { null }?.let { return it }
        if (video != null) {
            video.obj("dynamicCover").arr("urlList").firstStr().ifEmpty { null }?.let { return it }
            video.obj("dynamic_cover").arr("url_list").firstStr().ifEmpty { null }?.let { return it }
        }
        var images = detail.arr("images")
        if (images.len() == 0) images = detail.arr("image_list")
        images.objAt(0).arr("url_list").firstStr().ifEmpty { null }?.let { return it }
        return null
    }

    /**
     * 提取 vid：优先 play_addr.uri → playAddr[0].uri → video.uri。
     * 返回的必须是纯 ID：纯图集作品级节点里抖音会把 uri 塞成一条 mp3 的完整 URL，
     * 那种拼进原画接口只会得到废链，一律当没有 vid。
     */
    private fun extractVid(videoInfo: JSONObject?): String? {
        if (videoInfo == null) return null
        val candidates = listOf(
            videoInfo.obj("play_addr").str("uri"),
            videoInfo.arr("playAddr").objAt(0).str("uri"),
            videoInfo.str("uri")
        )
        for (u in candidates) {
            if (u.isEmpty()) continue
            if (u.contains("://") || AUDIO_HINT_RE.containsMatchIn(u)) continue
            return u
        }
        return null
    }

    /** 拼接原画播放地址（唯一原画接口） */
    private fun buildOriginalPlayUrl(vid: String?, ratio: String = "default"): String? {
        if (vid.isNullOrEmpty()) return null
        return ORIGINAL_PLAY_ENDPOINT + "?video_id=" + Uri.encode(vid) + "&ratio=$ratio&line=0"
    }

    /** 传入 vid，拿 302 后的原画直链；任一环节失败则回退拼接的原画地址 */
    private fun resolveOriginalVideoUrl(vid: String?, ratio: String = "default"): String? {
        val fallback = buildOriginalPlayUrl(vid, ratio) ?: return null
        val resolved = Http.redirectChain(fallback, Http.DESKTOP_UA, 3).lastOrNull()
        return resolved ?: fallback
    }

    /** 批量转换 vid：去重 + 数量上限（超出的不在结果中，由调用方回退拼接地址） */
    private fun resolveVidBatch(vidList: List<String>): Map<String, String> {
        val cache = mutableMapOf<String, String>()
        vidList.filter { it.isNotEmpty() }.distinct().take(VID_RESOLVE_MAX_COUNT).forEach { vid ->
            resolveOriginalVideoUrl(vid)?.let { cache[vid] = it }
        }
        return cache
    }
}
