package com.jh.shortvideoparser.core

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * 网络层，直接照搬「鲸解析」的 Net.java：
 * 走系统 HttpURLConnection、手动跟跳转、带全套 Accept 头、简易 cookie 罐。
 *
 * 之所以不用 OkHttp —— B 站 CDN（mcdn 节点）会对请求头/协议版本挑刺，
 * 实测 OkHttp 默认那套头会吃 403，而这里这套在鲸解析上一直能下。
 */
object Net {

    const val UA_IOS = "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) " +
            "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1"

    const val UA_AND = "Mozilla/5.0 (Linux; Android 13; SM-S9180) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    const val UA_PC = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    private const val ACCEPT =
        "text/html,application/xhtml+xml,application/xml;q=0.9," +
                "image/avif,image/webp,*/*;q=0.8"

    /** 简易 cookie 罐：同域自动带上，B 站 buvid3、抖音 ttwid 都吃这个 */
    private val JAR = ConcurrentHashMap<String, MutableMap<String, String>>()

    fun cookieOf(host: String): String {
        val m = JAR[host] ?: return ""
        if (m.isEmpty()) return ""
        return m.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun putCookie(host: String, name: String, value: String) {
        JAR.getOrPut(host) { mutableMapOf() }[name] = value
    }

    fun getCookie(host: String, name: String): String = JAR[host]?.get(name).orEmpty()

    private fun eatCookies(host: String, c: HttpURLConnection) {
        runCatching {
            for ((k, list) in c.headerFields) {
                if (k == null || !k.equals("Set-Cookie", true)) continue
                for (line in list ?: continue) {
                    if (line == null) continue
                    val eq = line.indexOf('=')
                    if (eq <= 0) continue
                    val name = line.substring(0, eq).trim()
                    val end = line.indexOf(';', eq)
                    val value = (if (end > 0) line.substring(eq + 1, end) else line.substring(eq + 1)).trim()
                    if (name.isEmpty() || value.isEmpty()) continue
                    putCookie(host, name, value)
                }
            }
        }
    }

    fun interface Progress {
        fun on(got: Long, total: Long)
    }

    private fun open(
        url: String,
        ua: String?,
        referer: String?,
        timeout: Int,
        extra: Map<String, String>?
    ): HttpURLConnection {
        var current = url
        repeat(8) {
            val c = URL(current).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = timeout
            c.readTimeout = timeout
            c.setRequestProperty("User-Agent", ua ?: UA_PC)
            if (referer != null) c.setRequestProperty("Referer", referer)
            c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
            c.setRequestProperty("Accept", ACCEPT)

            var hasCookie = false
            extra?.forEach { (k, v) ->
                if (k.equals("Cookie", true)) hasCookie = true
                c.setRequestProperty(k, v)
            }
            if (!hasCookie) {
                val host = URL(current).host
                val ck = cookieOf(host)
                if (ck.isNotEmpty()) c.setRequestProperty("Cookie", ck)
            }

            val code = c.responseCode
            eatCookies(URL(current).host, c)

            if (code in intArrayOf(301, 302, 303, 307, 308)) {
                val loc = c.getHeaderField("Location")
                c.disconnect()
                if (loc == null) throw IOException("跳转没给地址")
                current = if (loc.startsWith("/")) {
                    val u = URL(current)
                    u.protocol + "://" + u.host + (if (u.port > 0) ":" + u.port else "") + loc
                } else loc
                return@repeat
            }
            if (code >= 400) {
                c.disconnect()
                throw IOException("HTTP $code")
            }
            return c
        }
        throw IOException("跳转次数太多")
    }

    /** GET 文本 */
    @Throws(IOException::class)
    fun get(
        url: String,
        ua: String = UA_PC,
        referer: String? = null,
        extra: Map<String, String>? = null
    ): String {
        val c = open(url, ua, referer, 20000, extra)
        return try {
            readAll(c.inputStream)
        } finally {
            c.disconnect()
        }
    }

    /** 只拿重定向后的最终地址 */
    @Throws(IOException::class)
    fun follow(url: String, ua: String = UA_AND): String {
        val c = open(url, ua, null, 15000, null)
        val real = c.url.toString()
        c.disconnect()
        return real
    }

    fun readAll(input: InputStream): String {
        val bo = ByteArrayOutputStream()
        val buf = ByteArray(16384)
        var n = input.read(buf)
        while (n > 0) {
            bo.write(buf, 0, n)
            n = input.read(buf)
        }
        return String(bo.toByteArray(), Charsets.UTF_8)
    }

    /** 把 url 的内容写进 out，返回字节数 */
    @Throws(IOException::class)
    fun download(
        url: String,
        out: OutputStream,
        ua: String = UA_AND,
        referer: String? = null,
        cb: Progress? = null
    ): Long {
        val c = open(url, ua, referer, 25000, null)
        try {
            val ins = c.inputStream
            var total = c.contentLengthLong
            if (total <= 0) total = -1
            val buf = ByteArray(32768)
            var got = 0L
            var tick = 0
            var n = ins.read(buf)
            while (n > 0) {
                out.write(buf, 0, n)
                got += n
                if (cb != null && (++tick % 8 == 0 || got == total)) cb.on(got, total)
                n = ins.read(buf)
            }
            out.flush()
            cb?.on(got, total)
            if (got < 1024) throw IOException("只收到 $got 字节")
            return got
        } finally {
            runCatching { c.disconnect() }
        }
    }

    fun closeQuietly(c: Closeable?) {
        runCatching { c?.close() }
    }
}
