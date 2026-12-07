package com.jh.shortvideoparser.parser

import com.jh.shortvideoparser.core.*
import com.jh.shortvideoparser.model.*
import org.json.JSONObject

/**
 * B 站解析：view 拿标题与分 P，playurl 分别取「合流视频」和「最好音轨」。
 * 逻辑对齐鲸解析的 Bili.java。
 *
 * - 视频：走 html5 接口拿合流 mp4（CDN 友好），拿不到退回 dash 视频轨（无声音）
 * - 音频：fnval=4048 拿 dash，优先无损 FLAC，否则取码率最高的 AAC
 *
 * 每个直链都附带备用地址：原地址 → 接口给的 backup_url → 换镜像域名。
 * 下载/播放必须带 Referer: https://www.bilibili.com/ 与一致的 UA，否则 403。
 */
class BilibiliParser(private val cookie: String = "") {

    companion object {
        private const val VIEW_API = "https://api.bilibili.com/x/web-interface/view?"
        private const val PLAY_API = "https://api.bilibili.com/x/player/playurl?"
        private val BV_RE = Regex("BV[0-9A-Za-z]{10}")
        private val AV_RE = Regex("(?i)(?:^|\\W)av(\\d{3,12})")
        private val SHORT_RE = Regex("https?://b23\\.tv/[A-Za-z0-9]+")
        private val HOST_RE = Regex("""^https?://[^/]+/""")
        private val MIRRORS = listOf(
            "https://upos-sz-mirrorhw.bilivideo.com/",
            "https://upos-sz-mirrorcoso1.bilivideo.com/",
            "https://upos-sz-mirrorali.bilivideo.com/",
            "https://upos-sz-mirrorcos.bilivideo.com/"
        )
    }

    fun parse(input: String): ParseResult {
        val text = extractShareUrl(input) ?: input.trim()
        val target = resolveId(text)

        val q = if (target.bvid.isNotEmpty()) "bvid=${target.bvid}" else "aid=${target.aid}"

        val viewRaw = apiGet(VIEW_API + q) ?: throw ParserException("解析失败！")
        val view = runCatching { JSONObject(viewRaw) }.getOrNull()
            ?: throw ParserException("解析失败！")
        if (view.optInt("code", -1) != 0) {
            throw ParserException("解析失败！" + view.str("message"))
        }
        val data = view.obj("data") ?: throw ParserException("解析失败！")

        val pages = data.arr("pages").toList()
        val cidOfFirst = if (pages.isNotEmpty()) pages[0].long("cid") else data.long("cid")

        val music = fetchBestAudio(q, cidOfFirst)

        val parts = mutableListOf<VideoPart>()
        if (pages.isEmpty()) {
            val urls = videoUrlsOf(q, cidOfFirst)
            parts.add(
                VideoPart(
                    index = 1,
                    title = data.str("title"),
                    durationSec = data.long("duration"),
                    url = urls.firstOrNull().orEmpty(),
                    backups = urls.drop(1)
                )
            )
        } else {
            pages.forEachIndexed { index, page ->
                val urls = videoUrlsOf(q, page.long("cid"))
                parts.add(
                    VideoPart(
                        index = index + 1,
                        title = page.str("part"),
                        durationSec = page.long("duration"),
                        url = urls.firstOrNull().orEmpty(),
                        backups = urls.drop(1)
                    )
                )
            }
        }

        val owner = data.obj("owner")
        return ParseResult(
            platform = "bilibili",
            type = MediaType.VIDEO,
            title = data.str("title"),
            author = owner.str("name"),
            avatar = owner.str("face"),
            cover = data.str("pic"),
            url = parts.firstOrNull()?.url.orEmpty(),
            backupUrls = parts.firstOrNull()?.backups.orEmpty(),
            parts = parts,
            music = music,
            durationSec = parts.firstOrNull()?.durationSec?.toDouble() ?: 0.0,
            createTime = data.long("pubdate")
        )
    }

    /** 原地址 + backup_url + 镜像换域名，去重 */
    private fun candidates(main: String, backups: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        if (main.isNotEmpty()) out.add(main)
        backups.filter { it.isNotEmpty() }.forEach { out.add(it) }
        val path = main.replaceFirst(HOST_RE, "")
        if (path.isNotEmpty() && !main.contains("upos-sz-mirror")) {
            MIRRORS.forEach { out.add(it + path) }
        }
        return out.toList()
    }

    private fun fetchBestAudio(q: String, cid: Long): MusicInfo? {
        val raw = apiGet(
            "${PLAY_API}${q}&cid=$cid&fnval=4048&fnver=0&fourk=1&platform=pc&high_quality=1"
        ) ?: return null
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (obj.optInt("code", -1) != 0) return null
        val dash = obj.obj("data").obj("dash") ?: return null

        val flacNode = dash.obj("flac").obj("audio")
        val flacUrl = flacNode.str("baseUrl").ifEmpty { flacNode.str("base_url") }
        if (flacUrl.isNotEmpty()) {
            val all = candidates(flacUrl, flacNode.strList("backupUrl") + flacNode.strList("backup_url"))
            return MusicInfo(
                url = all.first(),
                tag = "无损 FLAC",
                ext = "flac",
                backups = all.drop(1)
            )
        }

        val arr = dash.arr("audio")?.toList().orEmpty()
        val best = arr.maxByOrNull { it.optLong("bandwidth", 0L) } ?: return null
        var u = best.str("baseUrl")
        if (u.isEmpty()) u = best.str("base_url")
        if (u.isEmpty()) return null
        val kbps = best.optLong("bandwidth", 0L) / 1000
        val all = candidates(u, best.strList("backupUrl") + best.strList("backup_url"))
        return MusicInfo(
            url = all.first(),
            tag = if (kbps > 0) "AAC ~${kbps}kbps" else "AAC",
            ext = "m4a",
            backups = all.drop(1)
        )
    }

    /** 返回候选地址列表，第一个是主地址 */
    private fun videoUrlsOf(q: String, cid: Long): List<String> {
        val h5 = apiGet(
            "${PLAY_API}${q}&cid=$cid&platform=html5&high_quality=1&qn=80&fnver=0&fourk=1"
        )?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.takeIf { it.optInt("code", -1) == 0 }

        val durl = h5?.obj("data").arr("durl")
        if (durl != null && durl.len() > 0) {
            val first = durl.objAt(0)
            val main = first.str("url")
            if (main.isNotEmpty()) {
                val bks = mutableListOf<String>()
                bks.addAll(first.strList("backup_url"))
                bks.addAll(first.strList("backupUrl"))
                for (i in 1 until durl.len()) {
                    val u = durl.objAt(i).str("url")
                    if (u.isNotEmpty()) bks.add(u)
                }
                return candidates(main, bks)
            }
        }

        val pc = apiGet(
            "${PLAY_API}${q}&cid=$cid&fnval=4048&fnver=0&fourk=1&platform=pc&high_quality=1"
        )?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.takeIf { it.optInt("code", -1) == 0 }
        val vlist = pc?.obj("data").obj("dash").arr("video")?.toList().orEmpty()
        val best = vlist.maxByOrNull { it.optLong("bandwidth", 0L) } ?: return emptyList()
        var u = best.str("baseUrl")
        if (u.isEmpty()) u = best.str("base_url")
        if (u.isEmpty()) return emptyList()
        return candidates(u, best.strList("backupUrl") + best.strList("backup_url"))
    }

    private data class Id(val bvid: String = "", val aid: String = "")

    private fun resolveId(input: String): Id {
        BV_RE.find(input)?.let { return Id(bvid = it.value) }
        AV_RE.find(input)?.let { return Id(aid = it.groupValues[1]) }

        SHORT_RE.find(input)?.let { m ->
            val real = runCatching { Net.follow(m.value, Net.UA_AND) }.getOrNull()
                ?: throw ParserException("短链打不开")
            BV_RE.find(real)?.let { return Id(bvid = it.value) }
            AV_RE.find(real)?.let { return Id(aid = it.groupValues[1]) }
        }
        throw ParserException("没认出 BV 号或短链")
    }

    /** 带 buvid3 的 cookie：B 站接口偶尔甩 412，有它能少很多麻烦 */
    private fun ensureCookie() {
        if (cookie.isNotEmpty()) {
            cookie.split(";").forEach { part ->
                val t = part.trim().split("=", limit = 2)
                if (t.size == 2) Net.putCookie("api.bilibili.com", t[0], t[1])
            }
            return
        }
        if (Net.getCookie("api.bilibili.com", "buvid3").isNotEmpty()) return
        runCatching {
            val body = Net.get(
                "https://api.bilibili.com/x/frontend/finger/spi",
                Net.UA_AND,
                "https://www.bilibili.com/"
            )
            val d = JSONObject(body).optJSONObject("data") ?: return@runCatching
            val b3 = d.optString("b_3", "")
            val b4 = d.optString("b_4", "")
            if (b3.isNotEmpty()) {
                Net.putCookie("api.bilibili.com", "buvid3", b3)
                if (b4.isNotEmpty()) Net.putCookie("api.bilibili.com", "buvid4", b4)
            }
        }
    }

    private fun apiGet(url: String): String? {
        ensureCookie()
        return runCatching {
            Net.get(
                url,
                Net.UA_AND,
                "https://www.bilibili.com/",
                mapOf("Accept" to "application/json, text/plain, */*")
            )
        }.getOrNull()
    }
}
