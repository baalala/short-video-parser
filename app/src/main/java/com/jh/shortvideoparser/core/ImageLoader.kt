package com.jh.shortvideoparser.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 极简图片加载：内存缓存 + 按目标宽度采样解码，够 UI 用就行，不引第三方库。
 */
object ImageLoader {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    private val cache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 8).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    /** 异步加载到 ImageView；用 tag 防串图 */
    fun load(url: String, iv: ImageView, targetWidth: Int) {
        if (url.isEmpty()) return
        iv.tag = url
        val key = "$url@$targetWidth"
        cache.get(key)?.let {
            iv.setImageBitmap(it)
            return
        }
        pool.execute {
            val bmp = runCatching { fetch(url, targetWidth) }.getOrNull() ?: return@execute
            cache.put(key, bmp)
            main.post { if (iv.tag == url) iv.setImageBitmap(bmp) }
        }
    }

    private fun fetch(url: String, targetWidth: Int): Bitmap? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", Http.DESKTOP_UA)
            .header("Referer", refererFor(url))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body ?: return null
            val raw = body.bytes()
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
            val w = opts.outWidth
            if (w <= 0) return null
            var sample = 1
            while (w / (sample * 2) >= targetWidth.coerceAtLeast(64)) sample *= 2
            val real = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            return BitmapFactory.decodeByteArray(raw, 0, raw.size, real)
        }
    }

    private fun refererFor(url: String): String = when {
        url.contains("hdslb.com") || url.contains("bilibili") -> "https://www.bilibili.com/"
        else -> "https://www.douyin.com/"
    }

    fun clear() = cache.evictAll()
}
