package com.jh.shortvideoparser.core

import android.net.Uri
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 通用工具，对应 PHP 版中的 extractShareUrl / toHttps / ensureVideoMimeType 等辅助函数 */

private val URL_RE = Regex("""https?://[^\s"'<>]+""", RegexOption.IGNORE_CASE)

/** 从分享文本中提取首个 http(s) 链接，并去掉行尾跟随的引号或中英文标点 */
fun extractShareUrl(text: String): String? {
    val match = URL_RE.find(text) ?: return null
    return match.value.trimEnd('\\', '"', '\'', '，', '。', '；', ',', '.', ';')
}

/** http → https 统一，其余原样返回 */
fun toHttps(url: String?): String? {
    if (url.isNullOrEmpty()) return null
    return if (url.startsWith("http://")) "https://" + url.substring(7) else url
}

/**
 * 补齐视频直链的 mime_type=video_mp4（抖音 CDN 约定参数）。
 * 仅对 http(s) 地址生效；已存在 mime_type 参数则原样返回；
 * 带 fragment 时追加到 fragment 之前。仅用于视频地址。
 */
fun ensureVideoMimeType(url: String): String {
    if (url.isEmpty() || !url.startsWith("http", ignoreCase = true)) return url
    val hashPos = url.indexOf('#')
    val base = if (hashPos < 0) url else url.substring(0, hashPos)
    val fragment = if (hashPos < 0) "" else url.substring(hashPos)
    val query = try { Uri.parse(base).query } catch (e: Exception) { null }
    if (query != null && query.split('&').any { it.substringBefore('=') == "mime_type" }) return url
    return base + (if (base.contains('?')) "&" else "?") + "mime_type=video_mp4" + fragment
}

/** 1024 进制 B/KB/MB/GB/TB，最多两位小数且不保留尾部 0 */
fun formatSizeLabel(bytes: Long): String {
    if (bytes <= 0) return ""
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024 && unit < units.size - 1) {
        value /= 1024
        unit++
    }
    if (unit == 0) return "${Math.round(value)}B"
    var label = String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
    return label + units[unit]
}

/** 发布时间归一化：秒级直用，毫秒级（>=1e12）除一次 1000，非法/超范围归 0 */
fun normalizeCreateTime(value: Long): Long {
    if (value <= 0) return 0
    var ts = if (value >= 1_000_000_000_000L) value / 1000 else value
    if (ts < 1_000_000_000L || ts > 4_102_444_800L) return 0
    return ts
}

/** 固定东八区格式化为 yyyy-MM-dd HH:mm:ss，未知返回空串 */
fun formatPublishTime(createTime: Long): String {
    if (createTime <= 0) return ""
    val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    sdf.timeZone = TimeZone.getTimeZone("Asia/Shanghai")
    return sdf.format(Date(createTime * 1000))
}

/** 秒数格式化为 HH:mm:ss */
fun formatDuration(seconds: Long): String {
    val s = if (seconds > 0) seconds - 1 else 0
    return String.format(Locale.US, "%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
}

/** v26-web 播放域名统一替换（与 PHP / workers 版一致） */
fun replacePlayHost(url: String): String {
    return url.replaceFirst(Regex("://([^/]+)"), "://v26-luna.douyinvod.com")
}
