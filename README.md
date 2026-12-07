# 短视频解析（Android 源码）

基于以下三份 PHP 解析器逻辑移植的安卓端短视频直链解析工具，支持 **抖音 / 快手 / B 站**：

- `api/kuaishou/KuaishouSpider.php`
- `api/douyin/DouyinParser.php`（2026/10/19 版，免 Cookie 详情接口 + 原画 302）
- `api/bilibili/BilibiliParser.php`（新版多 P 合集）

参考仓库：jiuhunwl/short_videos（作者 JH-Ahua）。本项目为其解析逻辑的 Kotlin 移植。

## 技术选型

- Kotlin + OkHttp 4.12 + kotlinx-coroutines，JSON 使用 Android 内置 `org.json`，无其他第三方依赖
- minSdk 24 / targetSdk 34 / compileSdk 34，AGP 8.5.2，Kotlin 2.0.20，JDK 17
- 单 Activity 极简 UI：粘贴链接 → 解析 → 复制直链 / 浏览器打开；支持系统分享文本进入

## 目录结构

```
app/src/main/java/com/jh/shortvideoparser/
├── MainActivity.kt              # 界面与交互（协程调度解析）
├── core/
│   ├── Http.kt                  # OkHttp 封装：GET / 逐跳 302 / 最终地址 / HEAD 探测大小
│   ├── JsonExt.kt               # 空安全 JSON 取值扩展
│   └── Utils.kt                 # 链接提取、https 归一、mime_type 补齐、大小/时间格式化
├── model/
│   └── ParseResult.kt           # 三平台统一结果模型 + ParserException
└── parser/
    ├── ShortVideoParser.kt      # 统一入口：按域名分发
    ├── DouyinParser.kt          # 抖音：免 Cookie 详情接口、最高码率选取、vid 302 原画、图集/实况
    ├── KuaishouParser.kt        # 快手：INIT_STATE 优先 / APOLLO_STATE 兜底，图集/单图/视频
    └── BilibiliParser.kt        # B 站：b23.tv 还原、view + playurl 接口、多 P、镜像域名
```

## 各平台解析流程（与 PHP 版对齐）

### 抖音
1. 从分享文本提取首个链接，短链（v.douyin.com）逐跳跟随 302 拿真实地址
2. 提取 aweme_id（查询参数 vid/id/modal_id/v/s/pid → 路径末段去 .html）
3. 请求免 Cookie 详情接口 `api.amemv.com/aweme/v1/aweme/detail/`（移动端 UA，校验 status_code 与作品 ID）
4. 视频：bit_rate 按码率降序，v3-web 优先、v26-web 换域名 `v26-luna.douyinvod.com`；`playwm→play` 去水印；vid 走 `aweme.snssdk.com/aweme/v1/play/` 302 拿原画直链（失败回退拼接地址）；统一补 `mime_type=video_mp4`；HEAD 探测大小
5. 图集：images[].url_list 取原图；实况（live）另取每张图对应视频并批量转原画（上限 30 个 vid）

### 快手
1. 跟随重定向拿真实地址，识别 short-video / long-video / photo 类型与 ID
2. 抓页面 HTML，正则提取 `window.INIT_STATE`（含 JSON 容错清洗），过滤 `tusjoh` 前缀数据节点
3. 图集（ext_params.atlas.list，拼 `tx2.a.yximgs.com` 前缀）→ 单图（SINGLE_PICTURE）→ 视频（mainMvUrls / manifest）
4. 兜底：`window.__APOLLO_STATE__` 清洗后按 `VisionVideoDetailPhoto:{id}` 取数

### B 站
1. b23.tv 短链还原，路径提取 BV 号（也支持直接粘贴 BV 号）
2. `x/web-interface/view` 拿标题/封面/UP 主/分 P 列表
3. 逐 P 请求 `x/player/playurl`（platform=html5&high_quality=1&qn=112），durl 直链替换为 `upos-sz-mirrorhw.bilivideo.com` 镜像

## 使用与配置

1. Android Studio 打开本目录，等待 Gradle 同步后直接运行（源码未含 gradle wrapper，IDE 会自动补齐）
2. 可选 Cookie 配置（`ShortVideoParser` 中两个变量）：
   - `kuaishouCookie`：部分快手作品需要登录态才能拿到页面数据
   - `bilibiliCookie`：填入 `SESSDATA=...` 可获取更高清晰度
3. **B 站直链注意**：播放/下载必须携带 `Referer: https://www.bilibili.com/` 和与解析一致的 UA，否则 403。用系统浏览器直接打开可能失败，建议自建下载器时加上述请求头。

## 已知限制

- 平台接口与风控随时可能变化，解析失败时优先检查接口返回（错误信息已透传到界面）
- 快手 APOLLO_STATE 分支字段为参考实现的假设口径，个别字段可能为空
- B 站 html5 通道通常只能拿到较低清晰度；更高清晰度需登录 Cookie 且改用 dash 接口（fnval=16），本版保持与 PHP 参考实现一致
- 本工具仅供个人学习与研究，请遵守各平台服务条款，尊重内容版权，勿用于侵权传播

---

内容由 AI 生成
