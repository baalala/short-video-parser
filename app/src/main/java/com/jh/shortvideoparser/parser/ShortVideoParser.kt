package com.jh.shortvideoparser.parser

import android.net.Uri
import com.jh.shortvideoparser.core.extractShareUrl
import com.jh.shortvideoparser.model.ParseResult
import com.jh.shortvideoparser.model.ParserException

/**
 * 统一解析入口：从分享文本中识别平台并分发到对应解析器。
 * 在子线程（Dispatchers.IO）中调用。
 */
object ShortVideoParser {

    /** 快手可选 Cookie：部分作品需要登录态才能拿到页面数据 */
    @Volatile
    var kuaishouCookie: String = ""

    /** B 站可选 Cookie（SESSDATA 等）：配置后可拿更高清晰度 */
    @Volatile
    var bilibiliCookie: String = ""

    fun parse(text: String): ParseResult {
        if (text.isBlank()) throw ParserException("请输入分享链接")
        val url = extractShareUrl(text) ?: throw ParserException("未在文本中识别到有效链接")
        val host = runCatching { Uri.parse(url).host?.lowercase() }.getOrNull().orEmpty()

        return when {
            host.contains("douyin.com") || host.contains("iesdouyin.com") ->
                DouyinParser().parse(url)

            host.contains("kuaishou.com") || host.contains("chenzhongtech.com") ||
                host.contains("gifshow.com") || host.contains("kuaishouapp.com") ->
                KuaishouParser(kuaishouCookie).parse(url)

            host.contains("bilibili.com") || host == "b23.tv" ->
                BilibiliParser(bilibiliCookie).parse(url)

            else -> throw ParserException("暂不支持该平台链接（支持抖音 / 快手 / B 站）")
        }
    }
}
