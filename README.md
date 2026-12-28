# Meta — 115 网盘 302 影视中心 (MVP)

纯 Go 标准库实现的单文件 Web 影视应用：MoviePilot 风格发现页（TMDB / 豆瓣），对接 [jying.top](https://www.jying.top) 资源站，115 分享转存 → 生成 STRM → 302 直链播放，全格式（含 ISO）硬件加速转码。

## 快速开始

```bash
go build -o meta.exe .
./meta.exe -addr 127.0.0.1:8080 -data ./data
```

打开 http://127.0.0.1:8080 。**首次运行必须先在向导中创建管理员账号**（默认用户名 `admin`）：未创建账号前所有 `/api/*` 接口均返回 401（仅放行 `/api/auth/*`），浏览器只能看到初始化向导。之后每次访问都需要输入**用户名 + 密码**登录（会话 Cookie 30 天，连续 5 次错误锁定 30 秒）。老版本的单访问密码会在启动时自动迁移为 `admin` 管理员账号（旧会话 Cookie 也继续有效）。首页即发现页（`#/discover`）。详见下文「账号与权限」。

### 手机版 / TV 版（浏览器设备页面）

> 除桌面版外，服务端还提供面向手机 / TV 浏览器的网页设备页面；**原生 Android 手机端与 TV 端 App** 见下方「原生 Android 应用」。

- 手机版：`http://<host>:8080/m`（`#/m`，全屏手势播放 `#/m/play/:id`）
- TV 版：`http://<host>:8080/tv`（`#/tv`，遥控器播放 `#/tv/play/:id`）
- 未带路径直接访问根地址时按 UA 自动识别：Android TV / Google TV / SMART-TV / Tizen / Web0S / AFT 等 → TV 版；Mobi / Android / iPhone 等 → 手机版；其余为桌面版。桌面版顶栏也提供「手机版 / TV 版」入口。
- 手机版与 TV 版功能与桌面版对齐，共用 `web/device-shared.js` 中的同一套页面逻辑（发现 / 搜索 / 详情 / 115 资源查找与转存 / 影视库 / 系统设置六页），只在交互方式上区分触控与遥控器：
  - 发现：TMDB / 豆瓣来源切换、电影 / 电视剧、分类、筛选（年度 / 类型 / 地区 / 评分 / 排序）、分页加载
  - 搜索：TMDB + 豆瓣双结果，结果卡片直接进详情
  - 详情：海报 / 评分 / 简介 / 演员 / 相似推荐、「查找 115 资源」（列出 115 分享 / 磁力 / 电驴 ed2k，并按优先设置排序打「优先」标签；可筛选全部 / 仅 115 / 仅磁力 / 仅电驴 / 仅云下载，查找阶段 0 次取链接 + 5 分钟缓存 + 3 秒冷却）、复制、115 分享「转存并播放」、磁力/电驴「115云下载」
  - 影视库：类型分段（全部 / 电影 / 剧集）、搜索、分类 chips、筛选、排序、电影多版本自动合并成一张卡片（播放页可切换版本）、「合并多版本」元数据归并、多选批量删除（可选同步删除网盘）、补生成 STRM、复制播放地址、续播进度、分页
  - 系统设置：外观皮肤 / 115 网盘（扫码登录与 Cookie）/ 聚影账号 / TMDB 与代理 / 播放与硬件加速 / 自动计划转存 / 日志中心 / 访问安全，与桌面版一致
  - TV 端额外提供遥控器虚拟键盘（输入搜索词与表单文本）、图层焦点管理与返回键逐级返回

**手机版播放器手势**（参考 Ghosten-Player 手机端）
- 单击显隐控件（5 秒无操作自动隐藏）、双击左/右 1/3 快退/快进 15 秒、双击中间暂停/播放
- 横向拖动进度预览松手跳转；左半屏纵向拖动调亮度、右半屏调音量
- 长按 3.0x 倍速松手恢复；双指捏合 1–3x 缩放画面；锁屏键防误触
- 底部面板：倍速（0.5–3x）、画质、音轨切换、字幕（控制栏「字幕」按钮 / 设置面板快捷操作）、跳过片头/片尾（±5s 或设为当前位置/剩余）、自动连播、恢复缩放、快捷操作（复制播放地址 / 从头播放 / 截图 / 画中画 / 投屏）、播放信息（播放策略、视频流、音频流、STRM 文件）
- 「选集」面板：剧集列出分部剧集与每集观看进度；电影则展示影视库片单，可直接切换到其他影片
- 支持屏幕常亮（Wake Lock）、后台自动保存播放进度

**TV 版播放器遥控键**（参考 Ghosten-Player TV 端）
- 方向键移动焦点 / 选集与设置面板内选择；OK 确认；返回键收起面板或退出；菜单键打开设置
- OSD 进度条：← → 暂停并步进定位（步长 10/15/30/60/90 秒可选），OK 确认跳转并播放；↓ 从操作栏回到进度条
- 操作栏：上一集 / 播放暂停 / 下一集 / 选集（电影为片单）/ 倍速 / 画质 / 字幕 / 设置 / 退出
- 媒体键：播放暂停、快进、快退、上一集、下一集；片尾自动连播带 5 秒倒计时覆盖层
- 设置抽屉：倍速、画质、音轨、字幕（回车进入字幕抽屉，左右键直接微调字幕偏移 ±0.5s）、跳过片头、跳过片尾、自动连播、快进步长、从头播放、复制播放地址、截图、画中画、投屏，底部附播放信息（播放策略、视频流、音频流、STRM 文件）；选集抽屉显示集数并高亮当前集，非剧集时为影视库片单；字幕抽屉全程支持遥控器方向键选择、OK 确认、返回键关闭

手机版与 TV 版共用 `web/player-core.js` 播放内核（302 直连优先 → 失败提示外部播放器/手动服务器兜底（可配置自动回退 remux/transcode），ISO 缓存流程、断点续播、进度保存），设备偏好分别保存在 `localStorage` 的 `ms-player-mobile` / `ms-player-tv`，跳过片头片尾按影片保存在 `ms-skip-<id>`。

**原生 Android 应用（手机端 + TV 端，Gradle 多模块）**

`android/` 不再是 WebView 壳，而是 **纯原生 Android 工程**（Gradle 8.13 + AGP 8.13.2，纯 Java 代码构建 View，无 WebView、不加载网页资源），内置 **Media3 / ExoPlayer 1.9.0 + Jellyfin FFmpeg 解码扩展**（`org.jellyfin.media3:media3-ffmpeg-decoder:1.9.0+1`），两个相互独立、可同机共存的应用：

| 端 | 包名 | 入口 Activity | 说明 |
| --- | --- | --- | --- |
| 手机端 | `app.metastream.mobile` | `app.metastream.mobile.MainActivity` | 竖屏触控：底部导航（发现 / 搜索 / 影视库 / 设置）+ 全屏手势播放器，支持画中画、投屏、亮度 / 音量 / 缩放 / 锁屏手势 |
| TV 端 | `app.metastream.tv` | `app.metastream.tv.TvMainActivity` | 横屏遥控：左侧导航栏 + 内容区，`LEANBACK_LAUNCHER` 电视桌面入口、`android.software.leanback` 必需、触屏非必需，全 D-pad 焦点管理与遥控键位 |

- 工程结构：`android/core`（`app.metastream.core` 共享库：API 客户端 / Cookie 持久化 / 全部数据模型 / 会话与主题 / 字幕解析与控制器 / Media3 播放控制器与线路策略）、`android/mobile`、`android/tv`
- 功能与网页端对齐（全部对接服务端 `/api/*`，原生界面实现）：
  - **登录 / 初始化**：首次使用创建管理员账号、账号密码登录、会话 Cookie 按服务器地址持久化、切换服务器、115 账号信息与退出、主题 / 强调色 / 液态玻璃背景图跟随服务端 UI 设置
  - **发现**：TMDB / 豆瓣来源、电影 / 电视剧、分类、年度 / 类型 / 地区 / 评分 / 排序筛选、分页加载
  - **搜索**：TMDB + 豆瓣双栏结果
  - **详情**：海报、评分、简介、导演 / 演员、相似推荐；「查找 115 资源」按聚影条目展示 115 分享 / 磁力 / 电驴，支持筛选、优先级与配额信息、复制链接（懒解析 + 次数提示）、115 分享「转存并播放」、磁力 / 电驴「115云下载」、重复入库确认、转存结果列表（文件 / 大小 / STRM 路径 / 直接播放）
  - **影视库**：全部 / 电影 / 剧集分段、搜索、分类、筛选、排序、分页；多版本合并卡片与版本切换、多选批量删除（可选同步删网盘）、补生成 STRM、复制播放地址、续播进度、合并多版本、整理 STRM 目录
  - **系统设置**（管理员 13 个标签页；成员 / 访客仅个人设置）：服务器地址、外观皮肤（主题 / 强调色 / 背景图上传与删除）、115 网盘（扫码登录渠道切换 + 二维码轮询 + 手动 Cookie + 账号信息）、聚影账号、TMDB 与代理（含连通性测试）、播放与硬件加速（编码器 / 画质 / 缓存 / 硬件检测与刷新 / 字幕 Key）、自动计划转存（开关、周期、规则增删改、优先级、立即运行 / 停止、进度与历史、清空已处理）、日志中心（统计 / 筛选 / 分页 / 配置 / 轮转 / 清空 / 导出）、目录与分类、账号管理（新建 / 编辑角色 / 播放权限 / 默认播放方式 / 有效期 / 禁用 / 删除）、访问安全（修改密码）、关于（版本 / 数据库 / 最近转存）
  - **非管理员**：个人设置（权限总览、默认播放方式、修改密码、退出登录）
- **内置解码原生播放器**（`core/PlayerController`，两端共用）：
  - Media3 `ExoPlayer` + `FfmpegRenderersFactory`（Jellyfin FFmpeg 解码扩展；APK 内置 `arm64-v8a / armeabi-v7a / x86 / x86_64` 四套 `libffmpegJNI.so`，无需系统解码器即可软解 HEVC / AC3 / DTS / TrueHD 等格式）
  - 与网页 `player-core.js` 一致的线路策略：**302 直连优先且不自动回退**；仅转发账号走 relay；ISO、显式指定编码器或 HDR 转码正色时走服务器 remux / transcode；失败面板提供「外部播放器 302 原画」「重试 302 直连」「服务器无损转封装（不转码）」「服务器转码兜底（H.264 + AAC）」「软件编码重试（x264）」「复制播放地址」
  - ISO 光盘镜像缓存进度轮询与取消、探测信息轮询（时长 / 音轨 / 字幕轨）、可解码音轨优选、内嵌字幕轨切换
  - 字幕：本地 SRT / ASS / SSA / VTT（自动识别 UTF-8 / UTF-16 BOM / GB18030）、OpenSubtitles 在线搜索与下载、字幕链接 / ZIP 导入、延迟 ±0.1s 微调、按影片记住字幕与偏移
  - 播放控制：倍速 0.5–3x、画质 原画 / 1080P / 720P / 480P、音轨切换、HDR 色彩（原画直通 / 转码正色）、跳过片头片尾（±5s / 设为当前 / 设为剩余）、片尾自动连播（开关 + 3 / 5 / 10 秒或不倒计时）、断点续播与进度上报、复制播放地址、外部播放器 302、截图（保存到应用图片目录）
  - 手机端手势：单击显隐控件、双击左 / 右 1/3 快退 / 快进 15s、双击中间暂停、拖动进度条、左半屏亮度 / 右半屏音量、长按 3x 倍速、双指缩放 1–3x、锁屏防误触；支持画中画与投屏入口
  - TV 端遥控：OSD 进度条（←/→ 按步长 10 / 15 / 30 / 60 / 90s 步进，OK 播放 / 暂停，↓ 回到进度条，↑ 或菜单键开设置）、媒体键（播放暂停 / 快进快退 / 上一集下一集 / 停止）、设置抽屉 / 选集与版本抽屉 / 字幕抽屉、片尾倒计时覆盖层、播放失败与 ISO 进度全屏面板
- 构建（需要 JDK 17+（本机 `gradle.properties` 指向 JDK 21）、Android SDK（compileSdk 36 / build-tools 35+）、Gradle 8.13；脚本自动查找 `GRADLE` / `./gradlew` / PATH / `E:/gradle-dist`）：

```bash
# Debug：构建手机端 + TV 端 debug APK -> android/dist/MetaStream-Mobile-<VERSION>-debug.apk 与 MetaStream-TV-<VERSION>-debug.apk
PROXY=http://127.0.0.1:9701 bash android/build.sh
# 先跑三模块单元测试再构建
PROXY=http://127.0.0.1:9701 bash android/build.sh --test

# Release：默认先跑单元测试再构建 -> dist/release-<VERSION>/android/MetaStream-Mobile|TV-<VERSION>-<abi>.apk（arm64-v8a / armeabi-v7a / x86 / x86_64 / universal）+ SHA256SUMS.txt
PROXY=http://127.0.0.1:9701 bash android/build-release.sh
bash android/build-release.sh --skip-tests
```

- 常用环境变量：`DEFAULT_SERVER`（预置服务器地址，Gradle 属性 `-PDEFAULT_SERVER=...`，默认 `http://192.168.31.178:8080`，App 内可改）、`PROXY`（透传给 Gradle 与 Robolectric 测试 JVM）、`GRADLE`、`ANDROID_HOME`、`OUT_DIR`（仅 release）
- 签名：默认使用 `android/debug.keystore`（不存在时脚本用 `keytool` 自动生成，CN=MetaStream，仅便于直接安装）；正式分发请替换 `mobile/build.gradle` 与 `tv/build.gradle` 中的 `signingConfigs.release`
- 单元测试：`core` 94 项（格式化 / 字幕解析与解码 / 字幕控制器 / 模型 Gson 映射 / ApiClient / 全部服务端端点 / 播放策略 / 会话与偏好）、`tv` 9 项（TV 工具与遥控键位 / 标签逻辑）、`mobile` 4 项（主题色板 / 标签 / 控件），共 107 项；命令：`cd android && gradle :core:testDebugUnitTest :mobile:testDebugUnitTest :tv:testDebugUnitTest`
- 安装：`adb install -r android/dist/MetaStream-Mobile-2.0.0-debug.apk`、`adb install -r android/dist/MetaStream-TV-2.0.0-debug.apk`；首次启动在登录页填写服务器地址（默认预填 `DEFAULT_SERVER`）

### 首次配置（系统设置 → 管理员共 11 个标签页，Android 应用内额外有「服务器地址」页；成员 / 访客只看到「个人设置」）

| 页面 | 说明 |
| --- | --- |
| 外观皮肤 | 深色 / 浅色 / 跟随系统，自定义主题色（默认 `#00c8a0`），实时预览；可选页面背景色（11 个预设 + 任意取色，面板 / 输入框自动混出同色系层次）；可上传自定义背景图（JPG / PNG / WebP / GIF，≤12MB），上传后全站（桌面 / 手机 / TV）自动切换为**液态玻璃主题**：背景图固定铺满，侧栏、顶栏、卡片、弹层与表单变为半透明毛玻璃并带高光描边；移除后恢复普通皮肤 |
| 115 网盘 | 扫码登录（微信 / 支付宝小程序 / 网页 / TV 等渠道，自动保存 Cookie），展示头像、昵称、容量、到期时间（不显示手机号）；也可手动粘贴 Cookie |
| 聚影账号 | 聚影 `www.jying.top` 站点地址与账号密码（仅保存在本机）；保存不会登录聚影，只在点击「查找 115 资源」时使用 |
| TMDB 与代理 | TMDB API Key / Access Token / 专属代理 / 语言 / API 与图片地址（带 Ping 测试）；豆瓣源不走代理 |
| 播放与硬件加速 | 内置 ffmpeg / ffprobe（随程序提供，启动时自动解压到 `data/bin`，无需填写路径）、编码器（自动 / nvenc / qsv / amf / software）、画质、字幕在线搜索 OpenSubtitles API Key（也可在字幕面板内直接填）、STRM 目录、缓存目录、外网访问地址；一键硬件检测（只识别独显与核显，过滤虚拟显卡） |
| 目录与分类 | 115 挂载目录名（默认 `MetaStream`）、分类模式（`MoviePilot 分类` 默认 / `平铺`）；一键把存量 STRM 整理进 MoviePilot 分类目录 |
| 自动计划转存 | 启用开关、资源转存间隔（秒）、扫描间隔、每轮最多转存、跳过影视库已有、试运行、优先转存设置（分辨率 / 最低分辨率 / 格式 / 原盘 / 音轨 / 链接类型 / 优先 115）、规则增删改启停、立即执行 / 停止、运行状态与历史记录 |
| 账号管理 | 仅管理员可见：新建账号（用户名 / 密码 / 角色）、修改角色、逐账号开关「允许添加资源」与「允许 NAS 纯转发」、设置默认播放方式（302 / relay）、重置密码、启用 / 停用、删除；不能停用 / 删除当前登录账号，且始终至少保留一个启用的管理员 |
| 日志中心 | 按级别 / 模块 / 时间 / 关键词查询与分页、请求 ID 与审计日志、JSONL 导出、手动轮转、清空索引、记录级别 / 保留天数 / 单文件大小 / SQLite 保留条数配置、轮转文件列表与下载 |
| 访问安全 | 修改当前账号密码、设置「我的默认播放方式」（302 直连 / NAS 纯转发，需开通权限）、退出登录；连续 5 次错误锁定 30 秒 |
| 关于 | 展示当前软件版本号（如 `v0.3.0`）、Go 版本与运行平台、SQLite 数据库引擎/路径/大小/表规模、挂载与 STRM 目录、最近转存记录；桌面侧栏品牌副标题与侧栏「关于」入口也显示版本号（手机 / TV 在「设置 → 关于」） |
| 服务器地址（仅 Android 应用） | 查看当前连接的服务器地址、修改并保存重连、一键填入默认地址；切换服务器不丢失原服务器数据 |

## 账号与权限

内置三级固定角色，账号只能由管理员在「系统设置 → 账号管理」中创建（无注册入口）。影视库、115 账号、聚影、TMDB、自动计划等**数据全局共享**，账号只决定「能看什么、能改什么」。

| 能力 | 管理员 | 成员 | 访客 |
| --- | --- | --- | --- |
| 浏览发现页 / 搜索 / 详情 / 影视库 | ✅ | ✅ | ✅ |
| 播放视频（302 直连 `/info` `/direct` `/frame`、进度、字幕） | ✅ | ✅ | ❌ |
| 服务器转发 / 流式转封装 / 转码（`/proxy` `/stream`）与「NAS 纯转发」默认播放方式 | ✅ | 逐账号开关 `allowRelay` | ❌ |
| 发现页添加资源（查找 / 转存 / 115 云下载：`/api/resources/*`、`/api/transfer`、`/api/offline/push`） | ✅ | 逐账号开关 `canAdd` | ❌ |
| 后台配置（设置保存、自动计划、影视库删除 / STRM / 多选、日志、账号管理） | ✅ | ❌（403） | ❌（403） |
| 个人设置：修改自己的密码、默认播放方式（需 `allowRelay`） | ✅ | ✅ | ✅（仅改密） |

- **普通用户看不到后台**：非管理员登录后侧栏 / 设置页只保留「个人设置」（权限总览、默认播放方式、修改密码、退出）；直接访问 `#/settings?tab=pan115` 之类的后台地址也只会渲染个人设置；手机版 / TV 版「设置」同理。`/api/bootstrap` 对非管理员做脱敏（不下发 TMDB Key、聚影账号、115 Cookie、自动计划规则、播放 SubKey）。
- **302 与 NAS 纯转发**：未开通 `allowRelay` 的账号只能 302 直连（播放器里不显示「服务器转封装 / 转码 / 转码正色 / 外部播放器 302」入口，302 失败也不会自动回退服务器中转）；开通后可在「个人设置 / 访问安全 → 我的默认播放方式」里自选「302 直连」或「NAS 纯转发（relay）」，选 relay 起播时 `/info` 直接返回 `mode=proxy`，由服务器转发原始流。逐账号开关被收回时，其 `relay` 偏好会自动复位为 `302`。
- **外部 302 地址**：带 `?key=<Auth.Secret>` 的 `externalDirectUrl` 只下发给管理员；`/api/play/*?key=` 免登录通道仍是管理员级密钥（给 Emby / Jellyfin 的 STRM 用），非管理员不会拿到该密钥。
- **会话与吊销**：会话 Cookie 为 `v2.<uid>.<exp>.<tokenVersion>.<hmac>`，PBKDF2-HMAC-SHA256（120000 次迭代，加盐）存储密码并兼容旧的加盐 SHA-256 哈希（登录成功时自动升级）。修改密码 / 管理员重置密码 / 停用账号都会递增 `tokenVersion` 立即使该账号的旧会话失效；管理员修改自己的密码还会轮换 `Auth.Secret`，让全部设备（含旧版单密码 Cookie 与外部 STRM `?key=`）重新登录。

## 核心流程

1. 在「发现」页按 TMDB / 豆瓣来源浏览电影、电视剧、动漫等分类，支持搜索与筛选。
2. 点击海报进入详情页 → 「查找 115 资源」：**这是 MetaStream 唯一会访问聚影（jying.top）查找接口的时机**，同时列出 **115 网盘分享、磁力与电驴 ed2k 链接**（自动过滤夸克等其他网盘），面板顶部提供「全部 / 仅 115 / 仅磁力 / 仅电驴 / 仅云下载」筛选与数量统计，并按「优先转存设置」自动排序。防风控规则：
   - 查找阶段严格只做 **1 次 `search` + 1 次 `Resources`（共 2 次上游请求）**，**0 次 Access（取真实链接）**——列表里未解析的条目显示「链接待解析」；本地登录态过期时会额外发生登录请求（csrf + login）。
   - 结果内存缓存 **5 分钟**，缓存内重复点击 0 次请求；查找冷却 **3 秒**（3 秒内重复查找返回 429）。
   - 保存聚影账号、打开设置、浏览发现页、播放等都不会访问聚影。
3. **只有点击具体条目的按钮才会取真实链接（Access）**：
   - 115 条目：「复制」或「转存并播放」；磁力 / 电驴条目：「复制」或「115云下载」。每次点击只解析当前这一条资源。
   - 解析出的真实链接在服务端缓存 **30 分钟**：先「复制」再「转存/115云下载」**不会重复消耗 Access**；同一资源并发多次点击通过 single-flight 合并成 **1 次** Access；不同资源的 Access 请求之间强制间隔 **≥1.2 秒**。
   - `access_ticket` 由服务端保管，前端只需传 `resourceId`；未登录 115 网盘时点击「转存并播放」或「115云下载」直接提示先登录，**不消耗任何聚影 Access**。
4. 点击 115 条目的「转存并播放」：校验 115 Cookie → （按需解析分享链接）→ 解析分享快照 → 按 MoviePilot 分类规则在网盘建目录（默认 `<挂载目录>/<电影|电视剧>/<二级分类>/<片名 (年份)>`）→ 转存 → 递归列出视频文件 → 写入分类后的 STRM（`<STRM目录>/<电影|电视剧>/<二级分类>/<片名 (年份)>[/Season XX]/...strm`）→ 进入影视库。
5. 点击磁力或电驴条目的「115云下载」：把 `magnet:` / `ed2k://` 链接推送到你 115 网盘的**云下载（离线下载）**，保存目录同样按 MoviePilot 分类写入 `<挂载目录>/<电影|电视剧>/<二级分类>/<片名 (年份)>`：
   - **115 秒下**（任务立即完成）且目录内已生成视频文件时，立刻扫描入库并生成 STRM，马上可播；
   - 仍在下载的任务立即返回提示，并由服务端后台监听（每 15 秒检查一次，最长 **20 分钟**），只有任务状态为**已完成**才自动入库（绝不抓取下载中的半成品）；更久未完成的资源可在 115 App 的「云下载」里查看进度，完成后到影视库「补生成 STRM」即可。
6. 打开播放页：
   - `direct`：**非 ISO 且默认音轨浏览器可解码（AAC/MP3 等）时优先 302 跳转 115 CDN**；`/api/play/{id}/direct` 按请求方自身的 `User-Agent` 向 115 取链并分 UA 缓存（115 CDN 会校验取链 UA 与播放 UA 一致，不一致返回 403），且关闭 Referer 发送；
   - **无声自动修复**：Chrome 等浏览器对 AC3/EAC3/DTS/TrueHD/AV3A 音轨会出现“有画面但无声、`video.error` 为空”的静默无声。已知默认音轨浏览器不兼容时（Android WebView / Edge 部分 Dolby 能力除外）直接走 `remux`（视频 `-c:v copy` 原画无损，音轨转 AAC 立体声）；302 直连起播后还有静音看门狗实测 `webkitAudioDecodedByteCount`（用户主动静音时不检测），确认无声后自动从当前位置切到服务器转封装并提示；remux 已知音轨使用严格映射（不用 `?` 静默丢音轨），fMP4 仅直拷 AAC；ffmpeg 缺解码器报错（含 `codec none`/`av3a`）会自动切换备用音轨（优先 AAC），且首分片（moof）输出前失败可继续走编码/音轨回退链；
   - 302 失败默认**不会自动切到服务器转发 `/proxy` 或 remux/transcode**，避免 NAS 悄悄产生大量上传流量：页面会提示改用外部播放器 302 原画（`/api/play/{id}/direct?key=...` 免登录 Cookie）或手动开启服务器转封装；如需浏览器播不了的 MKV 自动回退，可在「系统设置 → 播放与硬件加速 → 302 失败自动回退服务器转封装/转码」开启 `directFallback`；
   - `remux`：仅封装转 fMP4（-c copy），CPU 占用极低（仅在用户手动选择兜底或开启自动回退时触发）；
   - `transcode`：硬件编码（NVENC > QSV > AMF），失败自动回退软件编码（libx264 + AAC），输出 fMP4 流；
   - 直通播放遇到 HDR / 杜比视界偏色时，三端都可开启「直通偏色时转码正色」（`libplacebo` 色调映射转 SDR）；
   - ISO 光盘镜像：先缓存至 `data/cache/iso/<id>.iso`（显示进度），再由 ffmpeg 以 `dvdvideo:` / `bluray:` 协议读取。
   - **电影多版本切换**：同一部电影的多个版本（如 4K REMUX / 1080P WEB / 原盘 ISO）在影视库只展示一张卡片，标注版本数量；播放页（桌面「版本」菜单、手机「选集/版本」面板、TV 选集抽屉）可切换任意版本。版本标签自动从文件名与资源描述中识别分辨率、格式、原盘/REMUX/WEB、音轨（DTS-HD MA / TrueHD / Atmos / DD+ / AC3 等）及 HDR / 杜比视界等特性并打分排序；启动时及「影视库 → 合并多版本」会自动把同一电影的元数据（海报、评分、简介、分类）归并，不删除任何文件或 STRM。

### 发现页自动计划转存与防风控节奏

- 在发现页设置好筛选（分类：热门 / 高分 / 正在热映 / 华语 / 欧美 / 日韩 / 动画 / 纪录，以及年度、类型、地区、评分、排序、热度降序），点「加入自动转存」即生成一条规则；也可在「系统设置 → 自动计划转存」里新建 / 编辑 / 启停 / 删除规则。
- 后台按扫描间隔（默认 600 秒）执行：**扫描阶段**先取回所有启用规则（豆瓣与 TMDB）的发现列表并去重合并（同一部片两边都出现只查一次聚影，元数据优先用 TMDB 补全），**执行阶段**严格按合并后的列表顺序逐部访问聚影 → 跳过影视库已有影片（可关，**跳过项不占每规则扫描上限与每轮转存上限，也不访问聚影**）→ 在所有候选中按「优先转存设置」挑出全局最优版本 → 解析链接 → 115 转存或电驴 / 磁力云下载并生成 STRM。查找、取链接或转存任一步失败后都会从失败时刻起重新等满「资源转存间隔」，不会失败后立刻处理下一部。支持「试运行」（只查找并记录命中决策，**不取真实链接、不消耗 Access、不转存**，命中数同样受「每轮最多转存」约束）、「立即执行」与「停止」。
- **筛选真正生效与跳过记忆**：豆瓣规则与 TMDB 规则一样支持年度 / 类型 / 地区 / 评分 / 排序。TMDB 的「热门 / 高分 / 正在热映 / 正在播出」等预设分类在带筛选时会改走 `/discover` 等价查询（`top_rated` 默认评分降序，`now_playing / on_the_air` 未指定年度时取近 45 天到未来 30 天的上映窗口），并在本地按年度 / 评分 / 类型再兜底过滤；豆瓣筛选翻译为中文标签（如「电影,恐怖,2025」）+ 评分区间 + 排序码（U 综合 / S 评分 / R 最新），请求带全局 ≥3.5 秒节流与 20 分钟缓存（3 小时内旧数据兜底），空结果区分「限流报错」与「筛选无匹配」。自动计划会把每部候选的处理结果持久化到 SQLite `autoplan_seen` 表：**已转存永久抑制**、无符合优先条件的资源 / 影视库已有 **7 天内不再进入计划**、查找 / 取链接 / 转存失败按 **1 小时 → 6 小时 → 24 小时 → 72 小时** 退避；命中缓存的条目在扫描阶段直接过滤，**不访问聚影、不占每规则扫描与每轮转存上限**。状态面板显示「跳过缓存 N 条」，可点「清空跳过缓存」（`POST /api/autoplan/seen/clear`）重置；**试运行不写跳过缓存**。
- **防风控**：每个资源转存之间的间隔以秒为单位自定义（默认 60 秒，1–3600 秒），叠加既有 3 秒查找冷却、5 分钟查找缓存（自动计划与手动查找共用，同一标题 5 分钟内不重复访问聚影）、Access 单飞与 ≥1.2 秒间隔；查找阶段仍为 1 次 search + 1 次 Resources、0 次 Access，Access 只在实际转存 / 云下载时按单条触发；每一步结束后重新计时，失败同样等满间隔。
- **优先转存设置**：可按分辨率（4K / 1080P / 720P）、最低分辨率、格式（MKV / MP4 / ISO / TS）、盘型（原盘 / REMUX / WEB）、音轨（Atmos / TrueHD / DTS-HD / DTS / DD+ / AC3 / AAC）、链接类型（115 / 磁力 / 电驴 / 云下载）与「同分优先 115 直链」设置偏好；该设置同时作用于详情页资源列表排序与自动计划选源。
- **电驴链接**：聚影资源列表新增 `ed2k://` 链接展示，可按 ed2k 文件 hash 去重，并直接推送 115 云下载。

### 企业级日志系统

- 统一结构化 JSON 日志：级别（DEBUG / INFO / WARN / ERROR / FATAL）、模块、请求 ID（`X-Request-ID`）、HTTP 方法与路径、状态码、耗时、IP、结构化字段、错误与 panic 堆栈；登录 / 改密 / 配置变更写入 `audit` 审计日志。
- 敏感字段自动脱敏为 `***`（密码、Cookie、Token、API Key、CSRF、`access_ticket`、密钥等），URL 查询参数中的 `token` / `key` / `secret` / `cookie` / `password` 同样脱敏。
- 三路输出：控制台、内存 Ring Buffer、`<数据目录>/logs/meta.log`（按大小或跨天轮转为 `.log.gz` 归档，按保留天数与文件数清理），并通过 Hook 写入 SQLite `logs` 表。
- 桌面与手机 / TV 的「系统设置 → 日志中心」共用 `web/logcenter.js`：统计卡片、筛选分页、搜索、JSONL 导出、手动轮转、清空索引、日志配置（级别 / 保留天数 / 单文件上限 / 最大记录数）与轮转文件下载；对应 API 为 `/api/logs`、`/api/logs/stats`、`/api/logs/config`、`/api/logs/export`、`/api/logs/rotate`。

### 播放器字幕与在线搜索（桌面 / 手机 / TV 三端）

- **入口**：桌面端控制栏「字幕」按钮或快捷键 `C`（右侧抽屉）；手机端底部控制栏「字幕」按钮（底部弹出面板）；TV 端操作栏「字幕」按钮或设置抽屉「字幕」行（右侧抽屉，纯遥控器可操作）。切音轨、切画质或转码重启 ffmpeg 流（`-ss` 偏移）后字幕时间轴会自动重新对齐。
- **方式一：在线搜索（OpenSubtitles）**
  - 需要你自己的 OpenSubtitles 免费 API Key：到 [opensubtitles.com](https://www.opensubtitles.com/) 注册账号 → 个人主页 **API Consumers** → 创建一个 API Consumer（选 API 类型）即可生成 Key。
  - 在「系统设置 → 播放与硬件加速 → 字幕在线搜索 API Key」保存，或直接在字幕面板里粘贴「保存 Key」（保存后自动立即搜索）。未填 Key 时面板会给出输入框，且不会误报“没有找到字幕”。
  - 默认按当前影片的 TMDB ID + 集数（电视剧）智能匹配，也可切「按片名」或手动输入关键词，语言支持「中文+英文 / 仅中文 / 仅英文 / 全部语言」。
  - 请求走「TMDB 与代理」里配置的专属代理；字幕文件下载在服务端串行执行且间隔 ≥2 秒、内存缓存 6 小时，避免重复消耗 OpenSubtitles 每日下载额度。下载额度由 OpenSubtitles 官方账号策略决定（免费账号每日有配额）。
- **方式二：本地上传 / 字幕链接（无需 API Key，开箱即用）**
  - 本地字幕文件：支持 `.srt / .ass / .ssa / .vtt`，自动识别 UTF-8 / GB18030（GBK 简中常见编码）/ UTF-16，无需转码即可直接挂载到 `<video>`。
  - 字幕直链 / ZIP 压缩包：粘贴 `.srt/.ass/.vtt` 直链或字幕打包 `.zip` 下载地址（如字幕站附件直链），ZIP 内会优先挑选简体中文（`chs`/`简`）的 SRT；不支持 RAR 压缩包，粘贴网页 HTML 地址会明确提示。
- **延迟偏移与记忆**：支持 `-0.5s / -5s / +0.5s / +5s / 归零` 微调；所选字幕按影片 ID 保存在浏览器 `localStorage`（`ms_sub_<itemId>`），下次打开同一影片自动恢复（包括片源内置字幕轨切换）。

## MoviePilot 分类目录、SQLite 数据库与版本号

### MoviePilot 目录分类（网盘转存 + STRM）
分类规则对齐 [MoviePilot `config/category.yaml`](https://github.com/jxxghp/MoviePilot/blob/v3/config/category.yaml)，按声明顺序首个命中生效；多字段条件为 AND，同一字段多个值为 OR：

- 电影（一级目录 `电影`）：`动画电影`（genre_ids 含 16）→ `华语电影`（original_language 为 zh/cn/bo/za，缺失时按中国/港澳台地区回退）→ `外语电影`（兜底）
- 剧集（一级目录 `电视剧`）：`国漫`（动画 + CN/TW/HK）→ `日番`（动画 + JP）→ `纪录片`（99）→ `儿童`（10762）→ `综艺`（10764/10767）→ `国产剧`（CN/TW/HK）→ `欧美剧`（US/FR/GB/DE/ES/IT/NL/PT/RU/UK）→ `日韩剧`（JP/KP/KR/TH/IN/SG）→ `未分类`

目录层级（网盘与 STRM 一致）：
- 电影：`<挂载目录>/电影/<二级分类>/<片名 (年份)>/`，STRM 为 `<STRM目录>/电影/<二级分类>/<片名 (年份)>/<文件>.strm`
- 剧集：`<挂载目录>/电视剧/<二级分类>/<剧名 (年份)>/`，STRM 为 `<STRM目录>/电视剧/<二级分类>/<剧名 (年份)>/Season XX/<文件>.strm`

115 分享「转存」与磁力「115云下载」共用同一套建目录逻辑；重新生成或点「设置 → 目录与分类 → 一键整理现有 STRM 到分类目录」会自动迁移旧 STRM 并清理空文件夹。在「目录与分类」里也可切回 `平铺`（`<挂载目录>/<片名>`）。

### SQLite 数据库
- 使用纯 Go 驱动 `modernc.org/sqlite`，保持 `CGO_ENABLED=0` 静态编译与交叉编译（不依赖 CGO / gcc）。
- 数据库文件为 `<数据目录>/meta.db`（WAL 模式），表包括 `kv_config`（配置）、`library_items`（影视库与播放进度，含索引列与完整字段 JSON）、`transfer_records`（转存/云下载记录，含状态与网盘路径）、`logs`（结构化日志索引）、`meta`（版本与迁移标记）。
- 首次升级启动时自动把旧 `<数据目录>/config.json` 导入 SQLite，随后把原文件改名为 `config.json.bak` 备份，后续读写只走 SQLite。
- 自定义背景图保存在 `<数据目录>/ui/bg-<token>.<ext>`（仅保留最新一张），背景色与背景图令牌记录在 `kv_config` 配置的 `ui.bgColor / ui.bgImage`；通过 `POST/DELETE /api/settings/ui/background` 上传或移除，`GET /api/ui/background?v=<token>` 读取（需登录会话）。

### 版本号与 Docker 镜像自动升版本
- 根目录 `VERSION` 是唯一版本源；默认写入 `internal/server/version.go`，构建镜像时通过 `-ldflags "-X meta/internal/server.Version=..."` 注入二进制，前端 `/api/bootstrap`、`/api/about` 与「关于」页展示同一版本号。
- 每次打包/推送镜像请使用发布脚本，**会自动递增版本号**并同时打 `:版本号` 与 `:latest` 两个标签推送 Docker Hub：

```bash
bash scripts/docker-release.sh                 # patch 自动 +1（如 0.3.0 -> 0.3.1），构建并推送
bash scripts/docker-release.sh --minor         # 次版本号 +1（0.3.1 -> 0.4.0）
bash scripts/docker-release.sh --version 1.0.0 # 指定版本号
bash scripts/docker-release.sh --build-only    # 只自动升版本并本地打包，不推送
bash scripts/docker-release.sh --no-bump       # 不递增版本，重新构建当前版本
bash scripts/docker-release.sh --full          # 走完整多阶段 Dockerfile（需拉取 golang:1.25-alpine 基础镜像）
```
Windows 也可直接双击或运行 `scripts\docker-release.bat`。默认使用「本地交叉编译 Linux 静态二进制 + `Dockerfile.prebuilt` 复用已含 QSV 驱动的运行时层」增量打包，镜像只增加十几 MB 二进制层；NAS 端保持 `docker-compose.yml` 的 `:latest` + `pull_policy: always`，执行 `docker compose pull && docker compose up -d` 即可更新。

## 目录结构

```
main.go                 入口（flag: -addr, -data）
internal/store          配置、影视库、播放进度、转存记录与日志的 SQLite 持久化（meta.db，自动迁移 config.json）
internal/logx           企业级结构化日志核心：分级、脱敏、Ring Buffer、JSONL 轮转与 gzip 归档、保留期
internal/pan115         115 API：扫码登录、账号、目录、分享转存、云下载（离线下载 offline.go）、M115 加密下载直链
internal/jying          jying.top 只读接口 + 标题匹配（Levenshtein + 年份 + 类型）+ 资源质量/优先级检测（priority.go）
internal/tmdb           TMDB 客户端（支持专属 HTTP 代理）
internal/douban         豆瓣搜索 / 发现 / 移动页详情解析
internal/media          ffmpeg 探测、内置 ffmpeg/ffprobe 解压、硬件加速识别、编码参数构建、probe、ISO 判断
internal/media/bundled  Windows 构建内嵌的 ffmpeg.exe / ffprobe.exe（不入库，用 scripts/fetch-ffmpeg.sh 获取）
internal/server         HTTP 路由、设置、发现、资源查找与懒解析转存（resource.go）、云下载推送与监听（offline.go）、字幕代理与导入（subtitles.go）、播放/转码/ISO 缓存、电影多版本合并（versions.go）、资源优先排序（priority.go）、自动计划转存（autoplan.go）、日志 API（logs.go）
web/                    内嵌前端（index.html / style.css / app.js，原生 JS SPA；player-core.js 共用播放内核、subtitles.js 三端字幕模块、logcenter.js 三端日志中心、autoplan.js 三端自动计划转存、device-shared.js 设备端共享功能页、mobile.js 手机版、tv.js TV 版、device.css 设备版样式）
android/                原生 Android 工程（Gradle 多模块：core 共享库 / mobile 手机端 / tv 电视端；内置 Media3 + FFmpeg 解码器；build.sh Debug 构建、build-release.sh Release 构建、gradle-common.sh 公共脚本）
scripts/                 辅助脚本（fetch-ffmpeg.sh：下载内置 ffmpeg.exe / ffprobe.exe）
```

## 依赖

- Go 1.25+（构建期）；运行期零外部依赖（SQLite 使用纯 Go modernc.org/sqlite，数据库文件 `<数据目录>/meta.db`）
- ffmpeg：**Windows 版已内置**到 `meta.exe`（通过 `go:embed` 打入 ffmpeg.exe + ffprobe.exe，启动时解压到 `<数据目录>/bin` 并优先使用，设置页无需填写路径）；Linux / macOS 构建不内嵌，需系统安装 ffmpeg（Docker 镜像已通过 apk 安装）。重新获取内置二进制：`bash scripts/fetch-ffmpeg.sh`（可用 `FFMPEG_SRC` 指定本机带硬件编码器的 ffmpeg.exe）

## NAS / Docker 核显硬件加速（Intel QSV，如 N6005 / N5105 / N100）

Docker 镜像已内置完整 Intel 硬解转码运行时，无需在宿主机装驱动以外的软件：

- `intel-media-driver`（iHD VAAPI 驱动，支持 N6005 Jasper Lake 与 Gen8+ 核显）与 `libva-intel-driver`（i965 老核显兜底）
- `intel-media-sdk`（QSV 硬件运行时，提供 `libvpl` 加载的 `libmfxhw64.so.1`）与 `libva-utils`（`vainfo` 排查工具）
- `mesa-vulkan-intel` + `vulkan-loader`（libplacebo Vulkan HDR/杜比视界色调映射）与 `pciutils`（显卡型号识别）

**启用步骤**：
1. 在 NAS 宿主机确认核显节点存在：`ls -l /dev/dri`，应能看到 `renderD128`（Intel 核显通常还有 `card0`），驱动为 `i915`（`cat /sys/kernel/debug/dri/0/name` 或 `lspci` 可确认）。
2. 编辑 compose，挂载设备（`docker-compose.fnos.yml` 默认已挂载，`docker-compose.yml` 需取消注释）：
   ```yaml
   devices:
     - /dev/dri:/dev/dri
   ```
   若容器以非 root 用户运行，还需把运行用户加入宿主机的 `render` / `video` 组（compose `group_add`），或确保渲染节点权限可读可写。
3. 更新镜像并重建容器（`:latest` 已缓存时必须 `pull`，`up -d` 本身不会拉新镜像）：
   ```bash
   docker compose pull
   docker compose up -d
   ```
   不在 NAS 上拉镜像也可自行构建：`docker build -t metastream:local .` 并把 compose 的 `image:` 改成 `metastream:local`。
4. 进入「系统设置 → 播放与硬件加速」查看硬件检测结果（或点「一键硬件检测」）：
   - 检测到的显卡中应出现 Intel UHD Graphics（Jasper Lake 等），标注「核显 / INTEL / 驱动 i915」，以及 `DRI 渲染节点 /dev/dri/renderD128`；
   - 硬件编码器实测中 `Intel Quick Sync` 应打勾并带「推荐」角标（编码参数：`-c:v h264_qsv`；若容器内自动会话初始化受限，程序会自动改用实测通过的 `-init_hw_device vaapi=... -init_hw_device qsv=...` + `hwupload` 管线）。

## 说明与限制（MVP）

- 115 实测流程（扫码 → 账号 → 转存 → 302 播放）需配置真实账号后才能端到端验证；本仓库不包含任何账号凭据。
- 聚影资源列表接口不返回真实分享链接，真实链接必须按资源单独调用 Access 换取；因此 MetaStream 在查找阶段完全不取链接（仅搜索 + 资源列表 2 次请求），把 Access 严格延后到用户点击复制 / 转存 / 云下载时按单条资源触发，并配合缓存、单飞与间隔限流保护账号。
- 豆瓣接口为非官方接口，若触发风控可能暂时不可用（返回空列表会被识别并提示限流，优先回退 3 小时内的缓存）；此时请切到 TMDB 源。豆瓣筛选走 `/j/new_search_subjects` 中文标签接口，仅返回首页 20 条；豆瓣请求有全局 ≥3.5 秒节流，连续扫描多组筛选会明显变慢，建议规则尽量精确、避免重复规则。
- 播放进度保存在浏览器 localStorage（并回写服务端 SQLite 的 `library_items`）；配置与影视库记录保存在 `data/meta.db`（首次升级自动迁移旧 `config.json` 并保留 `.bak`），删除 `data/` 即重置。
