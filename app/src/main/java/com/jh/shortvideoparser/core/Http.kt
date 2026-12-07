package com.jh.shortvideoparser.core

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.TimeUnit

/**
 * 网络请求封装（对应 PHP 版中的 curl 系列函数）
 * - get：普通 GET，可选是否自动跟随重定向
 * - redirectChain：逐跳跟随 302，返回每一跳的绝对 Location（对应 get_headers / followLocation）
 * - finalUrl：取重定向后的最终地址（对应 CURLOPT_FOLLOWLOCATION + CURLINFO_EFFECTIVE_URL）
 * - probeVideoSize：HEAD 探测视频真实字节大小（对应 probeVideoSize）
 */
object Http {

    const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/123.0.0.0 Safari/537.36"

    const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 13; 2210132C Build/TKQ1.220829.002) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/123.0.0.0 Mobile Safari/537.36"

    const val MAC_UA =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_14_6) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/94.0.4606.81 Safari/537.36"

    private val noRedirectClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val followClient: OkHttpClient = noRedirectClient.newBuilder()
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /** 基础 GET，失败返回 null */
    fun get(
        url: String,
        ua: String = DESKTOP_UA,
        headers: Map<String, String> = emptyMap(),
        followRedirects: Boolean = true
    ): String? {
        val builder = Request.Builder().url(url).header("User-Agent", ua)
        headers.forEach { (k, v) -> if (v.isNotEmpty()) builder.header(k, v) }
        return try {
            val client = if (followRedirects) followClient else noRedirectClient
            client.newCall(builder.build()).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 逐跳跟随 302（不自动 follow），返回每一跳的绝对 Location。
     * 非 3xx、无 Location 或请求异常时停止。
     */
    fun redirectChain(url: String, ua: String = DESKTOP_UA, maxHops: Int = 5): List<String> {
        val chain = mutableListOf<String>()
        var current = url
        repeat(maxHops) {
            val req = Request.Builder().url(current).header("User-Agent", ua).build()
            val resp = try {
                noRedirectClient.newCall(req).execute()
            } catch (e: Exception) {
                return chain
            }
            resp.use {
                if (it.code !in 300..399) return chain
                val location = it.header("Location") ?: return chain
                current = absolutize(current, location)
                chain.add(current)
            }
        }
        return chain
    }

    /** 取重定向后的最终地址；失败时返回原地址 */
    fun finalUrl(url: String, ua: String = DESKTOP_UA): String {
        return redirectChain(url, ua, 8).lastOrNull() ?: url
    }

    /**
     * HEAD 探测视频大小：不下载正文；
     * Content-Type 非 video/octet-stream 或失败一律返回 0（契约允许未知）。
     */
    fun probeVideoSize(url: String): Long {
        if (url.isEmpty()) return 0
        val req = Request.Builder().url(url).head().header("User-Agent", DESKTOP_UA).build()
        return try {
            followClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return 0
                val type = resp.header("Content-Type")?.lowercase().orEmpty()
                if (!type.contains("video") && !type.contains("octet-stream")) return 0
                resp.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 } ?: 0
            }
        } catch (e: Exception) {
            0
        }
    }

    /** 相对 Location 转绝对地址 */
    private fun absolutize(base: String, location: String): String {
        if (location.startsWith("http")) return location
        return base.toHttpUrlOrNull()?.resolve(location)?.toString() ?: location
    }
}
