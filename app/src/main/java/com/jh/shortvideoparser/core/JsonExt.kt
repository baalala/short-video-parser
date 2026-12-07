package com.jh.shortvideoparser.core

import org.json.JSONArray
import org.json.JSONObject

/** 空安全 JSON 取值扩展，对应 PHP 版中大量的 ?? [] / ?? '' 容错写法 */

fun JSONObject?.obj(key: String): JSONObject? = this?.optJSONObject(key)

fun JSONObject?.arr(key: String): JSONArray? = this?.optJSONArray(key)

fun JSONObject?.str(key: String): String {
    val v = this?.opt(key) ?: return ""
    return if (v == JSONObject.NULL) "" else v.toString()
}

fun JSONObject?.long(key: String, def: Long = 0L): Long = this?.optLong(key, def) ?: def

fun JSONObject?.dbl(key: String): Double? {
    if (this == null || !this.has(key)) return null
    val d = this.optDouble(key)
    return if (d.isNaN()) null else d
}

fun JSONObject?.bool(key: String): Boolean = this?.optBoolean(key, false) ?: false

fun JSONArray?.objAt(i: Int): JSONObject? = this?.optJSONObject(i)

fun JSONArray?.strAt(i: Int): String {
    val v = this?.opt(i) ?: return ""
    return if (v == JSONObject.NULL) "" else v.toString()
}

fun JSONArray?.firstStr(): String = strAt(0)

fun JSONArray?.len(): Int = this?.length() ?: 0

fun JSONArray?.toList(): List<JSONObject> {
    if (this == null) return emptyList()
    return (0 until length()).mapNotNull { optJSONObject(it) }
}

/** 取字符串数组，null/非法一律空列表 */
fun JSONObject?.strList(key: String): List<String> {
    val a = this?.optJSONArray(key) ?: return emptyList()
    return (0 until a.length()).mapNotNull {
        val v = a.opt(it)
        if (v == null || v == JSONObject.NULL) null else v.toString()
    }.filter { it.isNotEmpty() }
}
