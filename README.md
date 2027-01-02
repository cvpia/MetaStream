<div align="center">

# MetaStream

**把 115 网盘变成你的私人影视中心**

发现 · 检索 · 转存 · 播放 · 管理，一套纯 Go 单文件服务端 + 全平台原生客户端

[![Docker Pulls](https://img.shields.io/docker/pulls/xxoo520zls/metastream?style=for-the-badge&logo=docker&label=Docker%20Pulls)](https://hub.docker.com/r/xxoo520zls/metastream)
[![Docker Version](https://img.shields.io/docker/v/xxoo520zls/metastream?style=for-the-badge&logo=docker&label=Docker%20Tag)](https://hub.docker.com/r/xxoo520zls/metastream/tags)
[![Release](https://img.shields.io/github/v/release/cvpia/MetaStream?style=for-the-badge&logo=github)](https://github.com/cvpia/MetaStream/releases)
[![Build](https://img.shields.io/github/actions/workflow/status/cvpia/MetaStream/build-all.yml?style=for-the-badge&logo=githubactions&logoColor=white&label=Build)](https://github.com/cvpia/MetaStream/actions/workflows/build-all.yml)
[![Stars](https://img.shields.io/github/stars/cvpia/MetaStream?style=for-the-badge&logo=github)](https://github.com/cvpia/MetaStream/stargazers)

[![Go](https://img.shields.io/badge/Go-1.25%2B-00ADD8?style=flat-square&logo=go&logoColor=white)](https://go.dev/)
[![Android](https://img.shields.io/badge/Android-7.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](#-客户端矩阵)
[![Android TV](https://img.shields.io/badge/Android%20TV-Leanback-3DDC84?style=flat-square&logo=androidtv&logoColor=white)](#-客户端矩阵)
[![iOS](https://img.shields.io/badge/iOS-15%2B-000000?style=flat-square&logo=apple&logoColor=white)](#-客户端矩阵)
[![Docker](https://img.shields.io/badge/Docker-amd64%20%7C%20arm64-2496ED?style=flat-square&logo=docker&logoColor=white)](#-快速开始)

[项目主页](https://cvpia.github.io/MetaStream/) · [下载发布版](https://github.com/cvpia/MetaStream/releases) · [Docker Hub](https://hub.docker.com/r/xxoo520zls/metastream) · [问题反馈](https://github.com/cvpia/MetaStream/issues)

</div>

---

## 这是什么

MetaStream 是一个自托管的 115 网盘影视中心：纯 Go 标准库风格实现、单二进制部署，`go:embed` 内嵌全部前端资源，运行期零外部依赖（SQLite 使用纯 Go 驱动）。

- **找片**：TMDB / 豆瓣双源发现页与搜索，详情、演职员、相似推荐、筛选排序一应俱全
- **找资源**：Cue 检索网关 + PanSou 盘搜并行聚合，另可接入 **Prowlarr / Jackett（Torznab）BT 索引器**，列出 115 分享 / 磁力 / 电驴链接，全程防风控
- **存与播**：115 分享转存、磁力 / ed2k 云下载，按 MoviePilot 规则建目录并生成 STRM；播放走 302 原画直连，失败可手动切服务器转封装 / 硬解转码
- **内容筛选**：四层拦截广告片 / 预告片 / 几 MB 的短视频——候选级过滤、转存前文件级过滤、整包拒绝、入库后定时巡检，广告不进网盘不进库
- **多用户**：播放进度、收藏、继续观看按账号隔离；成员可提交**求片**（自动检索转存）与**追更订阅**（Sonarr / Radarr 式自动补集）
- **全平台**：Web（桌面 / 手机 / TV 自适应）、Android 手机、Android TV、iOS 原生客户端；Android 端还支持**不依赖服务端的本地独立模式**
- **自动化与告警**：发现页规则自动计划转存，跳过缓存 + 退避重试；115 失效、转存结果、求片完成、账号到期可推送 Webhook / Telegram / Server酱

## 系统架构

```mermaid
flowchart LR
    subgraph Clients["客户端"]
        W["Web 桌面 / 手机 / TV"]
        AM["Android 手机"]
        AT["Android TV"]
        IOS["iOS"]
    end

    subgraph Server["MetaStream Server（Go 单二进制）"]
        API["HTTP API + 内嵌前端"]
        ENG["检索 · 转存 · 自动计划"]
        PLAY["302 直链 · 转封装 · 转码"]
        DB[("SQLite meta.db")]
    end

    subgraph Up["外部服务"]
        CUE["Cue 检索网关"]
        PS["PanSou 盘搜"]
        TZ["Prowlarr / Jackett (Torznab)"]
        P115["115 网盘"]
        META["TMDB / 豆瓣"]
        OS["OpenSubtitles"]
        NTF["Webhook / TG / Server酱"]
    end

    W --> API
    AM --> API
    AT --> API
    IOS --> API
    AM -. "本地独立模式：本机直连 115 / Cue / PanSou" .-> P115

    API --> ENG
    API --> PLAY
    API --> DB
    ENG --> CUE
    ENG --> PS
    ENG --> TZ
    ENG --> P115
    ENG --> META
    PLAY --> P115
    API --> OS
    API -. "事件通知" .-> NTF
```

## 功能特性

<table>
<tr><td width="50%" valign="top">

**发现与检索**

- TMDB / 豆瓣双源发现页：热门 / 高分 / 热映 / 华语 / 欧美 / 日韩 / 动画 / 纪录等分类
- 年度 / 类型 / 地区 / 评分 / 排序筛选，分页加载；搜索双源结果
- Cue 网关 + PanSou 公共盘搜并行聚合，可按优先级排序并筛选 115 / 磁力 / 电驴 / 云下载
- 防风控：查找阶段 1 次 search + 1 次 Resources、0 次 Access；5 分钟结果缓存、3 秒冷却；真实链接 30 分钟缓存、单飞合并、≥1.2 秒间隔

**转存与整理**

- 115 分享「转存并播放」、磁力 / ed2k「115 云下载」，秒下立即入库，慢任务后台监听最长 20 分钟
- MoviePilot 分类规则自动建目录（电影 / 电视剧 → 二级分类 → 片名 (年份) / Season XX）
- 自动生成 STRM，支持一键整理存量 STRM、补生成、复制免登录播放地址
- PanSou 分享精准匹配版本与集号，剧集残缺先入库并记录进度、后续只补缺集

</td><td width="50%" valign="top">

**播放体验**

- 302 原画直连优先，按播放 UA 取链；失败不偷偷回退中转（可配置 `directFallback`）
- 浏览器无声自动修复：不兼容音轨（AC3 / DTS / TrueHD 等）自动 remux / 转 AAC
- 硬件转码 NVENC / QSV / AMF，失败回退软件 `libx264`；HDR / 杜比视界 `libplacebo` 转码正色
- ISO 光盘镜像缓存进度与客户端直读
- 电影多版本自动合并，播放页一键切换 4K REMUX / 1080P WEB / 原盘 ISO
- 字幕：OpenSubtitles 在线搜索（TMDB ID + 集数匹配）、本地 SRT / ASS / SSA / VTT、直链 / ZIP 导入、±0.5s 偏移记忆
- 断点续播、跳过片头片尾、倍速 0.5–3x、画质切换、音轨切换、自动连播

**影视库与自动化**

- 影视库分段 / 搜索 / 分类 / 筛选 / 排序 / 分页，多选批量删除（可选同步删网盘）；卡片一键收藏、「仅收藏」筛选
- 海报墙与元数据自动补全（TMDB / 豆瓣），本地模式转存时直接落库
- 自动计划转存：规则管理、试运行、跳过缓存（7 天 / 1h→6h→24h→72h 退避）、立即执行与停止、进度历史
- 「优先转存设置」按分辨率 / 格式 / 原盘 / 音轨 / 链接类型选源

**v0.5.0 新增：多用户 · 内容筛选 · BT · 求片订阅 · 告警**

- **多用户隔离**：播放进度、时长、最近播放按账号独立存储，互不覆盖；收藏 / 继续观看每账号一份；旧共享进度自动迁移给管理员
- **内容筛选（四层）**：① 候选级——标题关键词（预告 / 花絮 / 广告 / 抖音 / sample / trailer…）与体积阈值直接过滤候选；② 文件级——转存前后逐文件按名称+体积再筛，被拦文件移入 115 回收站；③ 整包兜底——全是广告直接拒绝转存且不再重试；④ 定时巡检——探测时长过短的短视频自动移出影视库。默认电影 < 300MB、单集 < 60MB、时长 ≤ 60s，阈值可调，支持「仅标记」观察模式与自定义关键词
- **BT 索引器**：兼容 Prowlarr（`/1/api`）与 Jackett（`/api/v2.0/indexers/all/results/torznab/api`）的 Torznab 协议，与 Cue / PanSou 并行检索、按做种数排序，磁力走 115 云下载；只做检索聚合，不内置任何站点
- **求片**：成员提交片名 → 服务端自动「检索 → 优选 → 转存 → 入库」并回写状态；**追更订阅**：电影入库即完成，剧集按 TMDB 总集数持续补缺集（巡检频率可调，默认 6 小时，支持手动立即巡检）
- **通知推送**：115 登录失效、转存完成 / 失败、求片与订阅结果、账号即将到期，支持通用 JSON Webhook / Telegram Bot / Server酱 / Bark，设置页可发测试通知；全部事件可自定义推送模板（首行标题 + 正文 + `{{变量}}` 占位，未知占位符渲染为空），内置 MoviePilot 风格默认模板，一键恢复默认

**v0.5.3 新增：查找校准 · 来源分组**

- **查找校准**：以 TMDB 元数据（官方原名 + 年份）对 Cue / PanSou / BT 的合并结果做相关度校准——完全无关的直接剔除、年份不符的沉底、匹配度排序，不再混入大量同名无关资源
- **来源分组**：查找结果按来源打标（Cue 网关 / PanSou / BT 索引器），顶部标签按来源切换并显示数量

**v0.6.0 新增：VAAPI 硬件编码 · 内封字幕提取**

- **纯 VAAPI 编码器**：在 NVENC / QSV / AMF / VideoToolbox 之外新增 VAAPI（Intel/AMD 核显）候选，启动时按渲染节点实测可用性，QSV 初始化失败的机器自动落到 VAAPI，设置页可选 / 自动推荐
- **内封字幕提取**：自动识别 mkv 等容器内的文本字幕轨（SRT/ASS 等），按需后台提取为 WebVTT 并永久缓存；Web / Android / TV / iOS 四端字幕面板均可一键加载（图形字幕 PGS/VOB 自动标出不可提取）

**v0.7.0 新增：观看记录统计 · Bark · 备份恢复 · Trakt 同步**

- **观看记录与统计**：记录实际观看时长（自动忽略拖动与重播跳变），左侧新增「观看记录」页：累计时长 / 观看次数 / 今日与近 7 天 / 近 30 天时长柱图 / 最常观看排行 / 观看明细（可继续播放、单条移除、一键清空）
- **Bark 通知渠道**：在 Webhook / Telegram / Server酱 之外新增 Bark（iOS 即时推送），填设备 Key 即可，支持自建服务器地址
- **订阅巡检可视化**：巡检频率可调（15 分钟 – 7 天），每个订阅显示下次巡检时间，支持单条「立即巡检」与管理员「立即巡检全部」
- **一键备份恢复**：设置页「备份与同步」导出配置 + 影视库 + 追更订阅为 JSON，换机 / 重装后一键恢复
- **Trakt.tv 同步**：设备码授权连接 Trakt 账号，把本地看完（≥90%）的电影与剧集同步到 Trakt 观看记录
- **登录加固升级**：连续失败锁定改为递增锁定（30 秒 → 2 分钟 → 10 分钟 → 30 分钟）

**v0.8.0 新增：Android / TV 播放内核切换为 FSPlayer**

- **FSPlayer 内核**（ijkplayer + FFmpeg 8，LGPL-2.1）：替换原 Media3 + Jellyfin FFmpeg，`mediacodec` 硬解 HEVC / AV1 等视频、音轨软解 AC3 / DTS / TrueHD 兜底；`setOption` 统一注入 `mediacodec=1`、`framedrop=1`、`reconnect=1` 等参数
- **302 原画直连 + 蓝光 ISO 原盘**：直链沿用原有签名刷新 / 转封装修理 / 转码 fallback 链；蓝光 ISO 通过 FSPlayer 原生 `IMediaDataSource` 桥接 `IsoDataSource`，直接按 2MB Range 从 115 CDN 读取原盘（支持 seek、LRU 缓存、预取、签名过期自动刷新），全程不落盘、不转码、不经服务端中转
- **字幕与音轨**：内封文本字幕（ASS / SRT / VTT）统一走 FSPlayer 原生字幕轨切换与自定义字幕层；内嵌外挂 URL 字幕、PGS / DVDSUB / DVBSUB 图形字幕在面板中标出；音轨优先原生 `selectTrack` 无缝切换，失败回退重起流
- **构建范围**：FSPlayer 原生库仅提供 arm，APK ABI 收敛为 `arm64-v8a / armeabi-v7a`（+ `universal`），TV 端本地默认 ABI 从 `x86` 改为 `arm64-v8a`

**v0.9.0 新增：HTTPS 自签证书支持 · GitHub 版本更新提示**

- **HTTPS 自签名证书**：Android 手机 / Android TV 服务器地址页与设置页新增「信任自签名 HTTPS 证书」开关——为 NAS 反向代理或私有 CA 提供的 `https://` 地址跳过证书校验（同步作用于接口、封面图与服务器中转播放的 FFmpeg TLS 层）；未开启时填写 `https://` 若证书不受信任，会明确提示证书校验失败而不是笼统的“无法连接”
- **服务端更新检测**：后台启动后检测一次、之后每 6 小时请求 GitHub 最新 Release（API 限流时自动退回 releases/latest 重定向），内存缓存并失败退避；提供 `GET /api/update`（当前 / 最新版本、是否有更新、发布时间、更新说明、下载链接、检查时间、错误）、`POST /api/update/check`（立即检查）与 `POST /api/settings/update`（开关自动检查）
- **更新提示全端覆盖**：Web 侧栏出现「发现新版本」入口并在「关于」页展示更新卡片与更新说明；Android / TV「关于」页、iOS「设置 → 关于」同步显示新版本与发布页入口；发现新版本时还会通过已配置的 Webhook / Telegram / Server酱 / Bark 推送一条 `update.available` 通知（同一版本只推一次）

**v0.9.5 修复：Android / TV 所有片源画面全黑（有声音、进度正常、画面纯黑）**

- **根因**：v0.8.0 起自建的 `PlayerView` 与内部 `SurfaceView` 都设置了不透明黑色背景。它们绘制在窗口层，合成顺序位于 SurfaceView 独立图层之上，把视频画面整块盖住——解码、渲染、出帧全部正常，但屏幕只剩 UI 与黑底（302 直连、蓝光 ISO、服务器转码所有路径表现一致）
- **修复**：移除 `PlayerView`、`SurfaceView` 及手机 / TV 播放页的黑色背景（改透明），窗口层不再遮挡视频层；清屏由 GL / Vulkan 渲染器自己完成
- **诊断增强**：起播 3.5 秒后输出 `diag probe` 日志（`getSnapshot()` 回读的 `lit` 非黑占比 / `avg` 平均亮度 / `vfps` 输出帧率），区分「渲染为空」与「显示层被遮挡」
- **实测**（OnePlus PLR110 / Android 16）：302 直连、蓝光 ISO 原盘 HDR（Vulkan 零拷贝 + MediaCodec 硬解）、HDR10 转码正色、Dolby Vision 转码正色全部正常出画

**v0.9.4 修复：回退全局强制 Vulkan，恢复正常 302 / 直连硬件解码播放**

- **修复 302 / 直连黑屏**：v0.9.2 为蓝光 ISO 把 `video-renderer` 全局固定为 Vulkan，绕过了 FSPlayer 对 AHardwareBuffer（AHB）零拷贝能力的检测，设备不支持或 Vulkan 输出异常时所有硬件解码画面（含此前正常的 302 硬件直连 / 代理）全部黑屏。现恢复 `video-renderer=auto`：FSPlayer 在 API 24+ 仅在设备确有能力时启用 Vulkan+A 零拷贝，否则回退 OpenGL ES 3，302 / 直连 / 代理播放恢复 v0.9.0 的原有行为
- **硬解校验仅限 HDR 蓝光 ISO**：不再对普通 302 / 直连 / 代理片源强制校验硬解，避免 HDR 直连片源被误判报错；HDR 蓝光 ISO 仍严格校验「MediaCodec 硬件解码（`MEDIACODEC` 或 `AVCODEC_HW`）+ 实际出画」，绝不静默降级软件解码
- 保留 v0.9.3 的 `FFP_PROPV_DECODER_AVCODEC_HW = 4` 硬解识别与 `picture probe` 出画判定（`getSnapshot()` 失败时以 `getVideoOutputFramesPerSecond()` > 0 兜底）

**v0.9.3 修复：Android / TV 蓝光 ISO HDR 硬解被误判为未知解码器**

- **正确识别 FFmpeg 硬解类型**：FSPlayer 1.1.5 使用 FFmpeg `mediacodec` hwaccel 硬解 HEVC 10bit 时，帧格式为 `AV_PIX_FMT_MEDIACODEC`，`getVideoDecoder()` 返回的是 `FFP_PROPV_DECODER_AVCODEC_HW = 4`（硬件解码）而非旧 ijk 的 `MEDIACODEC = 2`；此前把 4 当作 `unknown(4)` 直接弹出「未能启用 MediaCodec 硬解」中断了播放。现同时认可 `4` / `2` 为硬件解码，仅当实际落到 `AVCODEC(1)` 软件解码或解码器始终未启动时才报错
- **画面健康检查更稳健**：`getSnapshot()` 回读失败时，若 FSPlayer 输出帧率 `getVideoOutputFramesPerSecond()` > 0（画面已送入输出），同样判定为已出画，避免零拷贝通路读回失败造成误报；日志新增 `picture probe` 行

**v0.9.2 修复：Android / TV 蓝光 ISO HDR 硬解画面（Vulkan 零拷贝，绝不降级软解）**

- **固定 Vulkan 硬解渲染后端**：FSPlayer 的 OpenGL ES 3 渲染器只接受 SDR 硬解帧，HDR / BT.2020 的 MediaCodec 帧会被直接拒收（声音正常、画面黑屏）；只有 Vulkan 后端通过 `AHardwareBuffer` 零拷贝导入 HDR 硬解帧并由 `hdr_common.glsl` 做 PQ / HLG 色调映射。播放器现固定 `video-renderer=2`（Vulkan）并始终开启 `mediacodec` / `mediacodec-hevc` 等硬解选项，蓝光 ISO 原盘（M2TS）继续走 115 CDN 直读（注：全局强制 Vulkan 已在 v0.9.4 回退为 `auto`，避免破坏 302 播放）
- **不再自动切换软件解码**：移除 v0.9.1 的软解兜底逻辑；若设备未启用 Vulkan 后端或 MediaCodec 硬解零拷贝不可用，会明确提示原因并保留硬解，不静默降级（可手动选择服务器转码兜底输出 SDR H.264，或外部播放器）
- 起播后回读一帧确认硬解画面确实输出（此前只靠 `VIDEO_RENDERING_START` 通知，渲染器丢帧时仍会误报成功）；日志新增 `prepared` / `hardware path` 两行记录解码器、渲染后端与 HDR 标记，便于排查

</td></tr>
</table>

**账号与安全 · 日志 · 界面**

| 模块 | 能力 |
| --- | --- |
| 三级角色 | 管理员 / 成员 / 访客；成员可逐账号开关「允许添加资源」`canAdd` 与「允许 NAS 纯转发」`allowRelay` |
| 访问安全 | 首次启动创建管理员；PBKDF2-HMAC-SHA256（12 万次迭代）存密码；会话 Cookie 30 天；改密 / 停用 / 登出自动递增 `tokenVersion` 吊销旧会话；连续 5 次失败锁定并递增（30 秒 → 2 分钟 → 10 分钟 → 30 分钟，仅信任可信代理的 XFF，可用 `MS_TRUSTED_PROXIES` 配置）；CORS 默认同源（`MS_CORS_ORIGINS` 白名单），附 `nosniff` / `X-Frame-Options` / `Referrer-Policy` 安全头；ffmpeg 转码全局 2 路并发上限，超限返回 429 |
| 日志中心 | 结构化 JSON 日志（级别 / 模块 / 请求 ID / 耗时 / IP），敏感字段脱敏，Console + Ring Buffer + JSONL 轮转 gzip + SQLite 索引，支持筛选、导出、轮转、清空、配置 |
| 外观皮肤 | 深色 / 浅色 / 跟随系统，自定义强调色与页面背景色；上传背景图自动切换液态玻璃主题，桌面 / 手机 / TV 全站同步 |
| 播放安全 | 302 与 NAS 纯转发（relay）可逐账号控制；外部 STRM `?key=` 免登录通道仅管理员可见 |

## 客户端矩阵

| 客户端 | 包名 / 形态 | 亮点 | 获取方式 |
| --- | --- | --- | --- |
| **Web 桌面版** | 服务端内嵌 | 完整发现 / 搜索 / 详情 / 资源 / 影视库 / 设置，桌面侧栏导航 | 部署后访问 `http://<host>:8080` |
| **Web 手机版** | 服务端内嵌 `/m` | 全屏手势播放器、底部导航、选集 / 版本面板、画中画 / 投屏入口 | 访问 `/m` 或按 UA 自动识别 |
| **Web TV 版** | 服务端内嵌 `/tv` | 遥控器焦点管理、虚拟键盘、OSD 进度条、步进定位、字幕抽屉 | 访问 `/tv` 或按 UA 自动识别 |
| **Android 手机端** | `app.metastream.mobile`（原生 Java） | FSPlayer（ijkplayer + FFmpeg 8）硬解，302 直连 / 蓝光 ISO 原盘直读；手势播放；**服务端模式 / 本地独立模式**双模式 | Releases 中的 `MetaStream-Mobile-*.apk` |
| **Android TV 端** | `app.metastream.tv`（原生 Java） | Leanback 电视桌面入口，全 D-pad 遥控焦点，同款播放内核 | Releases 中的 `MetaStream-TV-*.apk` |
| **iOS 端** | Swift 原生 App | 发现 / 搜索 / 详情 / 影视库 / 原生播放器 / 本地代理 / 字幕 | Releases 中的 `MetaStream-iOS-*.ipa`（未签名，需自签） |

### Android 端双运行模式

- **服务端媒体库模式**：连接自建 MetaStream 服务端，全部数据来自 `/api/*`，与 Web 端功能对齐
- **本地独立模式**（不依赖服务端）：本机直连 115、Cue 网关与 PanSou，影视库保存在本机 SQLite，`.strm` 写入本机目录；内置 FSPlayer（ijkplayer + FFmpeg 8，MediaCodec 硬解 HEVC / AV1，AC3 / DTS / TrueHD 等软解兜底），302 原画直连播放，蓝光 ISO 原盘经内置 `IMediaDataSource` 直接按 Range 读取 115 CDN 播放（不落盘、不转码）；设置项包含 115 网盘、Cue 检索网关、PanSou 搜索、TMDB 与代理、播放与 STRM、目录分类、自动转存、账号管理、访问安全、日志中心、关于、运行模式
- 内置库：APK 打包 `arm64-v8a / armeabi-v7a` 两套 FSPlayer 原生库（`libfsplayer.so`，内置 ijkplayer + FFmpeg 8）；本地构建默认手机端仅 `arm64-v8a`、TV 端 `arm64-v8a`，CI 发布 arm 双 ABI 与 `universal` 包

## 快速开始

### 方式一：Docker Compose（推荐）

```bash
mkdir -p metastream && cd metastream
cat > docker-compose.yml <<'EOF'
services:
  metastream:
    image: xxoo520zls/metastream:latest
    pull_policy: always
    container_name: metastream
    restart: unless-stopped
    ports:
      - "8080:8080"
    environment:
      - TZ=Asia/Shanghai
    volumes:
      - ./data:/data
    # Intel / AMD 核显硬件转码（按需取消注释）：
    # devices:
    #   - /dev/dri:/dev/dri
EOF
docker compose up -d
```

打开 `http://<NAS-IP>:8080`，**首次访问需先创建管理员账号**（默认用户名 `admin`）。

飞牛 NAS 用户可直接使用仓库中的 [`docker-compose.fnos.yml`](docker-compose.fnos.yml)（默认挂载 `/vol1/1000/docker/metastream:/data` 与 `/dev/dri`）。

### 方式二：Docker Run

```bash
docker run -d --name metastream --restart unless-stopped \
  -p 8080:8080 -v "$(pwd)/data:/data" \
  -e TZ=Asia/Shanghai \
  xxoo520zls/metastream:latest
```

[![Docker Pulls](https://img.shields.io/docker/pulls/xxoo520zls/metastream?style=flat-square&logo=docker&label=Docker%20Pulls)](https://hub.docker.com/r/xxoo520zls/metastream)

镜像已内置 `ffmpeg`、Intel iHD / i965 VAAPI 驱动、Intel Media SDK（QSV）、`mesa-vulkan-intel` + `libplacebo`（Vulkan 色调映射）与 `vainfo` / `pciutils`；宿主机仅需提供 `/dev/dri` 并取消 `devices` 注释即可启用核显硬解。

### 方式三：下载预编译二进制

到 [Releases](https://github.com/cvpia/MetaStream/releases) 下载对应平台文件：

| 平台 | 文件 | 说明 |
| --- | --- | --- |
| Linux x86_64 | `MetaStream-Server-<版本>-linux-amd64` | 需系统安装 `ffmpeg` |
| Linux ARM64 | `MetaStream-Server-<版本>-linux-arm64` | 适合 ARM 盒子 / 开发板 |
| Linux ARMv7 | `MetaStream-Server-<版本>-linux-armv7` | 老款 ARM 设备 |
| Windows x64 | `MetaStream-Server-<版本>-windows-amd64.exe` | 已内嵌 ffmpeg / ffprobe，开箱即用 |
| macOS Intel / Apple Silicon | `MetaStream-Server-<版本>-darwin-amd64 / -arm64` | 需系统安装 `ffmpeg` |

```bash
# Linux / macOS 示例
chmod +x MetaStream-Server-0.5.0-linux-amd64
./MetaStream-Server-0.5.0-linux-amd64 -addr :8080 -data ./data
```

### 方式四：从源码构建

需要 Go 1.25+：

```bash
go build -o meta .
./meta -addr 127.0.0.1:8080 -data ./data
```

启动参数：`-addr` 监听地址（默认 `:8080`），`-data` 数据目录（默认 `./data`，存放 `meta.db`、STRM、缓存与日志）。

## 客户端下载

所有产物随 `v*` 标签自动构建并发布到 [GitHub Releases](https://github.com/cvpia/MetaStream/releases)：

| 客户端 | ABI / 平台 | 文件示例 |
| --- | --- | --- |
| Android 手机 | `arm64-v8a`（推荐） | `MetaStream-Mobile-0.5.0-arm64-v8a.apk` |
| Android 手机 | `armeabi-v7a` / `universal` | `MetaStream-Mobile-0.5.0-*.apk` |
| Android TV | `arm64-v8a` / `armeabi-v7a` / `universal` | `MetaStream-TV-0.5.0-*.apk` |
| iOS | arm64（未签名 IPA） | `MetaStream-iOS-0.5.0-universal-unsigned.ipa` |
| 服务端 | 6 平台单二进制 | `MetaStream-Server-0.5.0-*.{bin,exe}` |
| 校验 | SHA-256 | `SHA256SUMS.txt`、`SHA256SUMS-ios.txt`、`*.sha256` |

Android 安装：`adb install -r MetaStream-Mobile-0.5.0-arm64-v8a.apk`，首次启动在登录页填写服务器地址（支持 `http://` 与 `https://`，自签名证书在地址页勾选「信任自签名 HTTPS 证书」），或选择「本地独立模式」直接扫码登录 115 使用。

## 首次配置

部署完成后进入「系统设置」，按需完成以下配置（管理员可见；成员 / 访客仅「个人设置」）：

| 设置页 | 说明 |
| --- | --- |
| 115 网盘 | 扫码登录（微信 / 支付宝小程序 / 网页 / TV 等渠道）或手动填写 Cookie |
| Cue 检索网关 | 使用内置主备网关，或填写自建地址与可选 Token |
| PanSou 搜索 | 默认内置公共盘搜 `https://so.252035.xyz`，可自定义地址、填访问令牌或禁用；与 Cue 并行查询 |
| TMDB 与代理 | TMDB API Key / Access Token、专属代理、语言、API 与图片地址，带连通性 Ping 测试 |
| 播放与硬件加速 | 编码器（自动 / NVENC / QSV / AMF / 软件）、画质、缓存、字幕 Key、外部访问地址、一键硬件检测 |
| 目录分类 | 115 挂载目录名（默认 `MetaStream`）、`MoviePilot 分类` / `平铺` 模式、一键整理存量 STRM |
| BT 索引器 | 添加 / 测试 / 删除 Torznab 索引器（Prowlarr / Jackett / 独立实例），Key 保存后不回显 |
| 内容筛选 | 启用开关、拦截 / 仅标记模式、电影与单集最小体积、广告时长阈值、自定义关键词 |
| 通知推送 | Webhook / Telegram / Server酱 配置、启用开关、发送测试通知、按事件自定义推送模板（恢复默认） |
| 自动计划转存 | 周期、间隔、每轮上限、优先转存设置、规则增删改、立即执行 / 停止、历史与跳过缓存 |
| 账号管理 | 新建 / 编辑账号与角色、逐账号 `canAdd` / `allowRelay` 开关、重置密码、禁用、删除 |
| 访问安全 | 修改密码、个人默认播放方式（302 直连 / NAS 纯转发） |
| 日志中心 | 统计、筛选分页、JSONL 导出、轮转、配置与清空 |
| 外观皮肤 | 主题、强调色、背景色、背景图（上传后全站液态玻璃） |
| 关于 | 版本号、Go 版本、运行平台、SQLite 规模、挂载与 STRM 目录、最近转存 |

### 核心流程一览

1. **发现 / 搜索**：在发现页按 TMDB 或豆瓣筛选，或直接搜索片名
2. **查找资源**：详情页「查找 115 资源」→ 同时检索 Cue 网关与 PanSou，列出 115 / 磁力 / 电驴并按优先级排序
3. **转存 / 云下载**：115 分享一键转存；磁力 / ed2k 推送 115 云下载 → 内容筛选剔除广告 / 样片 → 自动分类建目录 → 生成 STRM → 入库
4. **播放**：302 原画直连（非浏览器兼容音轨自动 remux）；需要转码时按硬件能力 NVENC / QSV / AMF → H.264 兜底；HDR 偏色可开 `libplacebo` 正色

## 自动构建与发布

仓库内置 GitHub Actions 工作流 [`.github/workflows/build-all.yml`](.github/workflows/build-all.yml)，推送到 `main`、打 `v*` 标签或手动触发时自动运行：

| 任务 | 内容 |
| --- | --- |
| Android | 运行 `core / mobile / tv` 单元测试；以 `-PallAbis=true` 构建手机端与 TV 端全部 ABI APK |
| Server Test | `go vet ./...` 与全量 `go test ./...` |
| Server Build | 交叉编译 6 个平台：`linux amd64 / arm64 / armv7`、`windows amd64`、`darwin amd64 / arm64` |
| Docker | buildx 多架构构建并推送 `xxoo520zls/metastream:<版本>` / `:latest` / `:main`（amd64 + arm64） |
| iOS | 复用 `ios-ipa.yml` 在 macOS runner 构建 ARM64 未签名 IPA |
| Release | 仅 `v*` 标签触发：汇总 Android / Server / iOS 全部产物发布 GitHub Release |

当前最新版本见 [`VERSION`](VERSION)；本地发版 Docker 镜像可使用 `scripts/docker-release.sh`（自动递增版本并推送 `:<版本>` 与 `:latest`）。

## 目录结构

```
main.go                 入口（flag: -addr, -data）；内嵌前端与资源
internal/store          SQLite 持久化：配置、影视库、播放进度、转存记录、日志（自动迁移旧 config.json）
internal/server         HTTP 路由：认证/账号、设置、发现、资源检索与懒解析转存、云下载、字幕、播放/转码/ISO、多版本、自动计划、内容筛选(sieve)、求片/订阅、通知、日志
internal/cuegateway     Cue 检索网关客户端（内置主备网关、资源优先级）
internal/torznab        Torznab 客户端（兼容 Prowlarr / Jackett BT 索引器）
internal/pansou         PanSou 盘搜客户端（115 分享 / 转存 / 集数匹配）
internal/pan115         115 API：扫码登录、账号、目录、分享转存、云下载、直链下载
internal/tmdb           TMDB 客户端（支持专属代理）
internal/douban         豆瓣搜索 / 发现 / 详情解析
internal/category       MoviePilot 分类规则
internal/media          ffmpeg 探测、内置 ffmpeg 解压、硬件加速识别与编码参数
internal/logx           结构化日志：分级、脱敏、Ring Buffer、JSONL 轮转 gzip
web/                    内嵌前端（原生 JS SPA：桌面 / 手机 / TV 共用播放内核与功能模块）
android/                原生 Android 工程（core 共享库 / mobile 手机端 / tv 电视端，FSPlayer + FFmpeg 8）
ios/                    iOS 原生 App（Swift，含本地代理与原生播放器）
docs/                   项目主页静态页
scripts/                构建与发布脚本（fetch-ffmpeg.sh、docker-release.sh 等）
```

## 免责声明

> **使用本项目即表示你已阅读并同意以下条款。请务必在遵守当地法律法规的前提下使用。**

1. **仅供学习与技术交流**：本项目为个人自用的技术研究与学习项目，代码按现状提供，不构成任何形式的商业产品或服务承诺；禁止将本项目用于任何商业用途、付费分发或盈利活动。
2. **不提供任何影视资源**：本项目不存储、不制作、不传播任何影视文件或版权内容，仅提供检索、转存与播放的客户端/服务端工具能力。所有影片元数据来自 TMDB / 豆瓣等公开接口，资源链接来自第三方检索接口（Cue 网关、PanSou 等）以及用户本人合法持有的 115 网盘账号，相关版权归原权利人所有，请支持正版。
3. **第三方服务风险**：Cue 网关、PanSou、TMDB、豆瓣、OpenSubtitles、115 网盘等均为非官方或第三方服务，接口可能随时变更、限流或失效；使用者应自行遵守各平台的用户协议与使用规则，因使用第三方服务产生的任何风险与纠纷由使用者自行承担。
4. **账号与数据安全**：你的 115 Cookie、访问令牌、TMDB Key、账号密码等敏感信息仅保存在你所部署的服务器本地（`data/meta.db`）或客户端本机，项目不收集、不上传任何用户数据。请妥善保管自己的配置与数据目录，切勿将包含敏感信息的 `data/` 目录公开分享。
5. **责任限制**：作者不对因使用、修改或分发本项目而产生的任何直接或间接损失（包括但不限于账号封禁、数据丢失、版权纠纷、服务中断）承担责任。如本项目内容无意侵犯了你的合法权益，请联系作者删除相关代码或内容。
6. **合规使用**：请勿将本项目用于任何违法违规用途；使用者应自行确认其所在地区的法律要求，并对其使用行为负全部责任。

## 致谢

- [TMDB](https://www.themoviedb.org/) / 豆瓣 提供影片元数据
- [FSPlayer](https://github.com/debugly/fsplayer)（ijkplayer + FFmpeg 8）提供 Android / Android TV 的硬解与软解播放内核
- [modernc.org/sqlite](https://gitlab.com/cznic/sqlite) 提供纯 Go SQLite 驱动

<div align="center">

**[⬆ 回到顶部](#metastream)** · 如果这个项目对你有帮助，欢迎点一个 Star ⭐

</div>
