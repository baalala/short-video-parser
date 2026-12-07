package com.jh.shortvideoparser.model

/** 解析失败异常，message 直接面向用户展示 */
class ParserException(message: String) : Exception(message)

enum class MediaType { VIDEO, IMAGE, LIVE, LIVE_PHOTO, MIXED, UNKNOWN }

data class MusicInfo(
    val title: String = "",
    val author: String = "",
    val cover: String = "",
    val url: String = "",
    /** 附注，比如「无损 FLAC」「AAC 320kbps」 */
    val tag: String = "",
    /** 建议扩展名，空则从地址猜 */
    val ext: String = "",
    /** 备用地址，主地址挂了挨个试 */
    val backups: List<String> = emptyList()
)

/** 实况照片：一张图 + 对应的短视频 */
data class LivePhoto(
    val image: String,
    val video: String
)

/**
 * 作品内的一个有序分片。
 * 抖音的图文作品（aweme_type=68）里，一张"图"可以挂 video：clip_type=4 是混排插的视频，
 * clip_type=5（带 live_photo_type）是实况图片；少数作品还会同时带作品级正片视频，
 * 所以按分片顺序统一建模，一条作品里可能有多个视频。
 * 实况按她定的口径拆成两格：先一个图片分片（静态图片），紧跟一个 isLive 的视频分片。
 */
data class Slide(
    val index: Int,
    val isVideo: Boolean,
    /** 图片地址；视频分片时为它的封面图 */
    val image: String = "",
    /** 视频主直链，图片分片为空 */
    val video: String = "",
    val videoBackups: List<String> = emptyList(),
    val durationSec: Double = 0.0,
    val sizeBytes: Long = 0L,
    val quality: String = "",
    /** 这个视频分片来自实况图片，界面标「实况 N」而不是「视频 N」 */
    val isLive: Boolean = false
) {
    val sizeLabel: String get() = com.jh.shortvideoparser.core.formatSizeLabel(sizeBytes)
}

/** B 站多 P 视频的单分 P 信息 */
data class VideoPart(
    val index: Int,
    val title: String,
    val durationSec: Long,
    val url: String,
    /** 备用地址 */
    val backups: List<String> = emptyList()
)

/** 三平台统一解析结果 */
data class ParseResult(
    val platform: String,                 // douyin / kuaishou / bilibili
    val type: MediaType,
    val title: String = "",
    val author: String = "",
    val avatar: String = "",
    val cover: String = "",
    val url: String = "",                 // 主直链（视频 / 单图）
    val backupUrls: List<String> = emptyList(),
    val images: List<String> = emptyList(),
    val livePhotos: List<LivePhoto> = emptyList(),
    /** 有序分片：图与视频混排的作品靠它还原成片的真实顺序 */
    val slides: List<Slide> = emptyList(),
    val parts: List<VideoPart> = emptyList(),
    val music: MusicInfo? = null,
    val quality: String = "",
    val durationSec: Double = 0.0,
    val sizeBytes: Long = 0L,
    val createTime: Long = 0L,
    val likeCount: Long = 0L
) {
    val sizeLabel: String get() = com.jh.shortvideoparser.core.formatSizeLabel(sizeBytes)
    val publishTime: String get() = com.jh.shortvideoparser.core.formatPublishTime(createTime)
}
