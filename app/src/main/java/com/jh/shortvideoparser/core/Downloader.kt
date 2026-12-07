package com.jh.shortvideoparser.core

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * 直接往系统「下载/短视频」里写文件。
 * Android 10+ 走 MediaStore，不需要任何权限；老系统退回公共目录（要写存储权限）。
 */
object Downloader {

    const val SUB_DIR = "短视频"


    data class Target(
        val name: String,               // 不含扩展名
        val urls: List<String>,         // 主地址在前，备用在后
        val ext: String,                // mp4 / jpg
        val mime: String,
        val referer: String? = null,
        val ua: String = Net.UA_AND
    )

    fun dirLabel(): String = "下载/$SUB_DIR"

    /** 下载单个目标；返回保存位置描述。onProgress(已下载, 总大小或 -1) */
    fun fetch(
        ctx: Context,
        target: Target,
        onProgress: (Long, Long) -> Unit
    ): String {
        val full = cleanName(target.name) + "." + target.ext
        return if (Build.VERSION.SDK_INT >= 29) {
            saveMediaStore(ctx, full, target, onProgress)
        } else {
            saveLegacy(ctx, full, target, onProgress)
        }
    }

    private fun saveMediaStore(
        ctx: Context,
        full: String,
        target: Target,
        onProgress: (Long, Long) -> Unit
    ): String {
        val cr = ctx.contentResolver
        val collection = Uri.parse("content://media/external/downloads")
        val rel = Environment.DIRECTORY_DOWNLOADS + "/" + SUB_DIR + "/"

        // 同名先删，重下即覆盖
        runCatching {
            cr.delete(
                collection,
                MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " +
                        MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                arrayOf(full, rel)
            )
        }

        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, full)
            put(MediaStore.MediaColumns.MIME_TYPE, target.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = cr.insert(collection, cv) ?: throw IllegalStateException("下载目录写不进去")

        var ok = false
        try {
            val os = cr.openOutputStream(uri) ?: throw IllegalStateException("拿不到写入流")
            val got = try {
                writeTo(target, os, onProgress)
            } finally {
                runCatching { os.close() }
            }
            if (got <= 0) throw IllegalStateException("没下到东西")
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            ok = true
        } finally {
            if (!ok) runCatching { cr.delete(uri, null, null) }
        }
        return dirLabel() + "/" + full
    }

    private fun saveLegacy(
        ctx: Context,
        full: String,
        target: Target,
        onProgress: (Long, Long) -> Unit
    ): String {
        var dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            SUB_DIR
        )
        if (!dir.exists() && !dir.mkdirs()) {
            dir = File(ctx.getExternalFilesDir(null), SUB_DIR)
        }
        if (!dir.exists()) dir.mkdirs()
        val f = File(dir, full)
        FileOutputStream(f).use { fos ->
            val got = writeTo(target, fos, onProgress)
            if (got <= 0) throw IllegalStateException("没下到东西")
        }
        return f.absolutePath
    }

    /** 最近一次失败的原始错误，给界面提示用 */
    @Volatile
    var lastError: String = ""
        private set

    /** 主地址挂了挨个试备用地址，每个地址再轮换几套请求头 */
    private fun writeTo(
        target: Target,
        os: OutputStream,
        onProgress: (Long, Long) -> Unit
    ): Long {
        var last: Exception? = null
        val combos = buildCombos(target)

        for (u in target.urls) {
            if (u.length < 10) continue
            for ((ua, ref) in combos) {
                val counter = longArrayOf(0L)
                try {
                    val n = Net.download(u, os, ua, ref) { g, t ->
                        counter[0] = g
                        onProgress(g, t)
                    }
                    lastError = ""
                    return n
                } catch (e: Exception) {
                    last = e
                    lastError = (e.message ?: e.javaClass.simpleName) + "  @ " +
                            u.substringAfter("://").substringBefore("/")
                    if (counter[0] > 0) throw e   // 已经写了一部分，没法重来
                }
            }
        }
        throw last ?: IllegalStateException("没有可用的下载地址")
    }

    /** 同一个地址换着法儿要：B 站 CDN 对 UA / Referer 组合很挑 */
    private fun buildCombos(t: Target): List<Pair<String, String?>> {
        val list = mutableListOf<Pair<String, String?>>()
        list.add(t.ua to t.referer)
        list.add(Net.UA_PC to t.referer)
        list.add(t.ua to null)
        list.add(Net.UA_PC to null)
        list.add(Net.UA_IOS to t.referer)
        list.add(Net.UA_AND to "https://m.bilibili.com/")
        return list.distinct()
    }

    /** 从地址尾巴猜扩展名 */
    fun guessExt(url: String, def: String): String {
        val path = url.substringBefore('?').substringBefore('#')
        val tail = path.substringAfterLast('.', "").lowercase()
        return when (tail) {
            "mp4", "m4v", "mov" -> tail
            "jpg", "jpeg", "png", "webp", "heic" -> tail
            "mp3", "m4a", "aac", "flac", "ogg", "wav" -> tail
            else -> def
        }
    }

    fun mimeOf(ext: String): String = when (ext) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "heic" -> "image/heic"
        "mov" -> "video/quicktime"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "aac" -> "audio/aac"
        "flac" -> "audio/flac"
        "ogg" -> "audio/ogg"
        "wav" -> "audio/wav"
        else -> "video/mp4"
    }

    private fun cleanName(s: String): String {
        var r = s.replace(Regex("[\\\\/:*?\"<>|\r\n\t]"), " ")
            .replace('\u0000', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
        while (r.startsWith(".")) r = r.substring(1)
        if (r.isEmpty()) r = "未命名"
        if (r.length > 80) r = r.substring(0, 80).trim()
        return r
    }
}
