package com.jh.shortvideoparser.parser

import com.jh.shortvideoparser.core.*
import com.jh.shortvideoparser.model.*
import org.json.JSONObject

/**
 * 快手解析（移植自 KuaishouSpider.php）
 * 重定向取真实地址 → 抓页面 → INIT_STATE 优先，APOLLO_STATE 兜底。
 * 支持短视频 / 长视频 / 图集 / 单图。
 *
 * @param cookie 可选。部分作品需要登录态 Cookie 才能拿到页面数据，
 *               在 ShortVideoParser.kuaishouCookie 中配置。
 */
class KuaishouParser(private val cookie: String = "") {

    /** 主入口 */
    fun parse(input: String): ParseResult {
        val url = extractShareUrl(input) ?: throw ParserException("未在文本中识别到有效链接")

        // 1. 获取重定向后的 URL
        val redirectUrl = Http.finalUrl(url)
        if (redirectUrl.isEmpty()) throw ParserException("无法获取有效链接")

        // 2. 获取页面内容
        val page = Http.get(
            redirectUrl,
            Http.DESKTOP_UA,
            mapOf(
                "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
                "Accept-Language" to "zh-CN,zh;q=0.9",
                "Cache-Control" to "no-cache",
                "Upgrade-Insecure-Requests" to "1",
                "Cookie" to cookie
            )
        ) ?: throw ParserException("页面内容获取失败")

        // 3. 识别类型和 ID
        val (contentType, contentId) = extractContentIdAndType(redirectUrl)
        if (contentId.isEmpty()) throw ParserException("无法识别的链接类型")

        // 4. INIT_STATE 优先，其次 APOLLO_STATE
        return extractFromInitState(page)
            ?: extractFromApolloState(page, contentId, contentType)
            ?: throw ParserException("未找到有效媒体信息")
    }

    /** 解析 window.INIT_STATE */
    private fun extractFromInitState(page: String): ParseResult? {
        val match = Regex("""window\.INIT_STATE\s*=\s*(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
            .find(page) ?: return null

        val jsonString = match.groupValues[1].trim().trimEnd(';')
        var data = runCatching { JSONObject(jsonString) }.getOrNull()

        // 解析失败时的容错处理（对应 PHP stripslashes + 特定错误串替换）
        if (data == null) {
            val cleaned = jsonString
                .replace(Regex("""\\(['"\\])"""), "$1")
                .replace("\"{\"err_msg\":\"launchApplication:fail\"}\"", "\"err_msg\",\"launchApplication:fail\"")
                .replace("\"{\"err_msg\":\"system:access_denied\"}\"", "\"err_msg\",\"system:access_denied\"")
            data = runCatching { JSONObject(cleaned) }.getOrNull() ?: return null
        }

        // 过滤有效数据：key 以 tusjoh 开头且含 fid 或 photo
        val root = data ?: return null
        val firstItem = root.keys().asSequence()
            .filter { it.startsWith("tusjoh") }
            .mapNotNull { root.optJSONObject(it) }
            .firstOrNull { it.has("fid") || it.has("photo") }
            ?: return null

        val photo = firstItem.obj("photo") ?: return null

        // 公共音乐信息
        val musicSource = photo.obj("music") ?: photo.obj("soundTrack")
        val music = musicSource?.let {
            MusicInfo(
                title = it.str("name"),
                author = it.str("artist"),
                cover = it.arr("imageUrls").objAt(0).str("url")
                    .ifEmpty { it.arr("avatarUrls").objAt(0).str("url") },
                url = it.arr("audioUrls").objAt(0).str("url")
            )
        }

        // 1. 图集
        val atlas = photo.obj("ext_params")?.obj("atlas")
        val atlasList = atlas?.arr("list")
        if (atlasList.len() > 0) {
            val images = (0 until atlasList.len()).map { "http://tx2.a.yximgs.com/" + atlasList.strAt(it) }
            return ParseResult(
                platform = "kuaishou",
                type = MediaType.IMAGE,
                title = photo.str("caption"),
                author = photo.str("userName"),
                avatar = photo.str("headUrl"),
                images = images,
                cover = images.firstOrNull().orEmpty(),
                music = MusicInfo(url = "http://txmov2.a.kwimgs.com" + atlas.str("music")),
                likeCount = photo.long("likeCount"),
                createTime = normalizeCreateTime(photo.long("timestamp"))
            )
        }

        // 2. 单张图片
        if (photo.str("photoType") == "SINGLE_PICTURE" || photo.bool("singlePicture")) {
            val imageUrl = photo.arr("coverUrls").objAt(0).str("url")
            if (imageUrl.isNotEmpty()) {
                return ParseResult(
                    platform = "kuaishou",
                    type = MediaType.IMAGE,
                    title = photo.str("caption"),
                    author = photo.str("userName"),
                    avatar = photo.str("headUrl"),
                    cover = imageUrl,
                    url = imageUrl,
                    images = listOf(imageUrl),
                    music = music,
                    likeCount = photo.long("likeCount"),
                    createTime = normalizeCreateTime(photo.long("timestamp"))
                )
            }
        }

        // 3. 视频
        if (photo.has("mainMvUrls") || photo.str("photoType") == "VIDEO") {
            var videoUrl = photo.arr("mainMvUrls").objAt(0).str("url")
            if (videoUrl.isEmpty()) {
                videoUrl = photo.obj("manifest").arr("adaptationSet").objAt(0)
                    .arr("representation").objAt(0).str("url")
            }
            if (videoUrl.isNotEmpty()) {
                return ParseResult(
                    platform = "kuaishou",
                    type = MediaType.VIDEO,
                    title = photo.str("caption"),
                    author = photo.str("userName"),
                    avatar = photo.str("headUrl"),
                    cover = photo.arr("coverUrls").objAt(0).str("url"),
                    url = videoUrl,
                    music = music,
                    likeCount = photo.long("likeCount"),
                    createTime = normalizeCreateTime(photo.long("timestamp"))
                )
            }
        }
        return null
    }

    /** 解析 window.__APOLLO_STATE__（兜底） */
    private fun extractFromApolloState(page: String, contentId: String, contentType: String): ParseResult? {
        val match = Regex("""window\.__APOLLO_STATE__\s*=\s*(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
            .find(page) ?: return null

        // 清理内联函数、尾逗号等非法 JSON 片段（与 PHP 版一致）
        val cleaned = match.groupValues[1]
            .replace(Regex("""function\s*\([^)]*\)\s*\{[^}]*\}"""), ":")
            .replace(Regex(""",\s*(?=[}\]])"""), "")
            .replace(";(:());", "")

        val apollo = runCatching { JSONObject(cleaned) }.getOrNull() ?: return null
        val client = apollo.obj("defaultClient") ?: return null
        val videoData = client.obj("VisionVideoDetailPhoto:$contentId") ?: return null

        val authorData = client.keys().asSequence()
            .filter { it.startsWith("VisionVideoDetailAuthor:") }
            .mapNotNull { client.optJSONObject(it) }
            .firstOrNull()

        val videoUrl = if (contentType == "long-video") {
            videoData.obj("manifestH265").obj("json").arr("adaptationSet").objAt(0)
                .arr("representation").objAt(0).arr("backupUrl").firstStr()
        } else {
            videoData.str("photoUrl")
        }
        if (videoUrl.isEmpty()) return null

        return ParseResult(
            platform = "kuaishou",
            type = if (contentType == "photo") MediaType.IMAGE else MediaType.VIDEO,
            title = videoData.str("caption"),
            author = authorData.str("name"),
            avatar = authorData.str("headerUrl"),
            cover = videoData.str("coverUrl"),
            url = videoUrl,
            images = if (contentType == "photo") listOf(videoUrl) else emptyList()
        )
    }

    /** 从真实地址中识别内容类型和 ID */
    private fun extractContentIdAndType(url: String): Pair<String, String> {
        val patterns = listOf(
            "short-video" to Regex("""/short-video/([^?]+)"""),
            "long-video" to Regex("""/long-video/([^?]+)"""),
            "photo" to Regex("""/photo/([^?]+)""")
        )
        for ((type, pattern) in patterns) {
            val m = pattern.find(url)
            if (m != null) return type to m.groupValues[1]
        }
        return "" to ""
    }
}
