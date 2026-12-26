# Meta — 115 网盘 302 影视中心 (MVP)

纯 Go 标准库实现的单文件 Web 影视应用：MoviePilot 风格发现页（TMDB / 豆瓣），对接 [jying.top](https://www.jying.top) 资源站，115 分享转存 → 生成 STRM → 302 直链播放，全格式（含 ISO）硬件加速转码。

## 快速开始

```bash
go build -o meta.exe .
./meta.exe -addr 127.0.0.1:8080 -data ./data
```

打开 http://127.0.0.1:8080 。**首次运行必须先在向导中设置访问密码**：未设置密码前所有 `/api/*` 接口均返回 401（仅放行 `/api/auth/*`），浏览器只能看到设置密码页，无法直接进入影视库；之后每次访问都需要输入密码登录（会话 Cookie 30 天，连续 5 次错误锁定 30 秒）。首页即发现页（`#/discover`）。

### 手机版 / TV 版

- 手机版：`http://<host>:8080/m`（`#/m`，全屏手势播放 `#/m/play/:id`）
- TV 版：`http://<host>:8080/tv`（`#/tv`，遥控器播放 `#/tv/play/:id`）
- 未带路径直接访问根地址时按 UA 自动识别：Android TV / Google TV / SMART-TV / Tizen / Web0S / AFT 等 → TV 版；Mobi / Android / iPhone 等 → 手机版；其余为桌面版。桌面版顶栏也提供「手机版 / TV 版」入口。
- 手机版与 TV 版功能与桌面版对齐，共用 `web/device-shared.js` 中的同一套页面逻辑（发现 / 搜索 / 详情 / 115 资源查找与转存 / 影视库 / 系统设置六页），只在交互方式上区分触控与遥控器：
  - 发现：TMDB / 豆瓣来源切换、电影 / 电视剧、分类、筛选（年度 / 类型 / 地区 / 评分 / 排序）、分页加载
  - 搜索：TMDB + 豆瓣双结果，结果卡片直接进详情
  - 详情：海报 / 评分 / 简介 / 演员 / 相似推荐、「查找 115 资源」（同时列出 115 分享与磁力、可筛选全部/仅 115/仅磁力，查找阶段 0 次取链接 + 5 分钟缓存 + 3 秒冷却）、复制、115 分享「转存并播放」、磁力「115云下载」
  - 影视库：类型分段（全部 / 电影 / 剧集）、搜索、分类 chips、筛选、排序、多选批量删除（可选同步删除网盘）、补生成 STRM、复制播放地址、续播进度、分页
  - 系统设置：外观皮肤 / 115 网盘（扫码登录与 Cookie）/ 聚影账号 / TMDB 与代理 / 播放与硬件加速 / 访问安全，六页与桌面版一致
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

手机版与 TV 版共用 `web/player-core.js` 播放内核（直连 → 代理 → remux → 硬编转码 → 软件编码兜底，HDR/杜比视界色调映射，ISO 缓存流程、断点续播、进度保存），设备偏好分别保存在 `localStorage` 的 `ms-player-mobile` / `ms-player-tv`，跳过片头片尾按影片保存在 `ms-skip-<id>`。

**Android 安装包（WebView 壳）**

仓库不包含原生 Android 工程，`android/` 是把网页版 `/m` 装进 Android WebView 的壳应用：

```bash
SERVER_URL=http://192.168.31.178:8080 bash android/build.sh   # 默认服务器地址写入 APK，输出 android/dist/MetaStream-android.apk
adb install -r android/dist/MetaStream-android.apk            # 或把 APK 传到手机手动安装
```

- 首次启动填写服务器地址（预填构建时的 `SERVER_URL`）；手机与电脑连同一个 Wi-Fi 即可访问；USB 调试时也可通过 `adb reverse tcp:8080 tcp:8080` 后填 `http://127.0.0.1:8080`，局域网连不上时应用会自动尝试这条回退地址
- 返回键逐级回退页面历史；到首页再按一次弹出「刷新页面 / 修改服务器地址 / 退出应用」
- 应用内 **系统设置 → 服务器地址**（仅 Android 应用内显示的首个标签页）：展示当前连接的服务器地址，可直接修改并保存重连（不写端口自动补 8080，可一键填入构建时的默认地址）；通过原生桥 `MSApp.getServer / getDefaultServer / setServer` 读写 SharedPreferences 并重新加载 `<新地址>/m`，切换后旧服务器上的数据不受影响
- 状态栏与导航栏颜色跟随网页当前主题（浅色主题用深色图标、深色主题用浅色图标，播放页切黑）：网页 `applyUI` / 路由 / 根元素属性变化时调用 `MSApp.setSystemBars(#rrggbb, darkIcons)`
- 支持网页全屏视频（沉浸式隐藏状态栏与导航栏）、退到后台时暂停视频、截图保存到相册 `Pictures/MetaStream`（原生桥 `window.MSApp.saveImage`，`device-shared.js` 的 `takeShot` 检测到桥时自动改用）、普通 http 文件下载交给系统 DownloadManager
- 构建不依赖 Gradle，只需 Android build-tools（aapt2 / zipalign / lib/d8.jar / lib/apksigner.jar）、platform 的 `android.jar` 与 JDK 11+，通过 `ANDROID_SDK` / `BUILD_TOOLS` / `PLATFORM_JAR` 指定工具位置

### 首次配置（系统设置 → 共 6 个标签页，Android 应用内额外有「服务器地址」页）

| 页面 | 说明 |
| --- | --- |
| 外观皮肤 | 深色 / 浅色 / 跟随系统，自定义主题色（默认 `#00c8a0`），实时预览 |
| 115 网盘 | 扫码登录（微信 / 支付宝小程序 / 网页 / TV 等渠道，自动保存 Cookie），展示头像、昵称、容量、到期时间（不显示手机号）；也可手动粘贴 Cookie |
| 聚影账号 | 聚影 `www.jying.top` 站点地址与账号密码（仅保存在本机）；保存不会登录聚影，只在点击「查找 115 资源」时使用 |
| TMDB 与代理 | TMDB API Key / Access Token / 专属代理 / 语言 / API 与图片地址（带 Ping 测试）；豆瓣源不走代理 |
| 播放与硬件加速 | 内置 ffmpeg / ffprobe（随程序提供，启动时自动解压到 `data/bin`，无需填写路径）、编码器（自动 / nvenc / qsv / amf / software）、画质、字幕在线搜索 OpenSubtitles API Key（也可在字幕面板内直接填）、STRM 目录、缓存目录、外网访问地址；一键硬件检测（只识别独显与核显，过滤虚拟显卡） |
| 访问安全 | 修改访问密码、退出当前登录；连续 5 次错误锁定 30 秒 |
| 服务器地址（仅 Android 应用） | 查看当前连接的服务器地址、修改并保存重连、一键填入默认地址；切换服务器不丢失原服务器数据 |

## 核心流程

1. 在「发现」页按 TMDB / 豆瓣来源浏览电影、电视剧、动漫等分类，支持搜索与筛选。
2. 点击海报进入详情页 → 「查找 115 资源」：**这是 MetaStream 唯一会访问聚影（jying.top）查找接口的时机**，同时列出 **115 网盘分享和磁力链接**（自动过滤夸克等其他网盘），面板顶部提供「全部 / 仅 115 / 仅磁力」筛选与数量统计。防风控规则：
   - 查找阶段严格只做 **1 次 `search` + 1 次 `Resources`（共 2 次上游请求）**，**0 次 Access（取真实链接）**——列表里未解析的条目显示「链接待解析」；本地登录态过期时会额外发生登录请求（csrf + login）。
   - 结果内存缓存 **5 分钟**，缓存内重复点击 0 次请求；查找冷却 **3 秒**（3 秒内重复查找返回 429）。
   - 保存聚影账号、打开设置、浏览发现页、播放等都不会访问聚影。
3. **只有点击具体条目的按钮才会取真实链接（Access）**：
   - 115 条目：「复制」或「转存并播放」；磁力条目：「复制」或「115云下载」。每次点击只解析当前这一条资源。
   - 解析出的真实链接在服务端缓存 **30 分钟**：先「复制」再「转存/115云下载」**不会重复消耗 Access**；同一资源并发多次点击通过 single-flight 合并成 **1 次** Access；不同资源的 Access 请求之间强制间隔 **≥1.2 秒**。
   - `access_ticket` 由服务端保管，前端只需传 `resourceId`；未登录 115 网盘时点击「转存并播放」或「115云下载」直接提示先登录，**不消耗任何聚影 Access**。
4. 点击 115 条目的「转存并播放」：校验 115 Cookie → （按需解析分享链接）→ 解析分享快照 → 在挂载目录（默认 `<挂载目录>/<标题>`）建文件夹 → 转存 → 递归列出视频文件 → 写入 STRM（`data/strm/...`）→ 进入影视库。
5. 点击磁力条目的「115云下载」：把磁力链接推送到你 115 网盘的**云下载（离线下载）**，保存目录为 `<挂载目录>/<片名>`：
   - **115 秒下**（任务立即完成）且目录内已生成视频文件时，立刻扫描入库并生成 STRM，马上可播；
   - 仍在下载的任务立即返回提示，并由服务端后台监听（每 15 秒检查一次，最长 **20 分钟**），只有任务状态为**已完成**才自动入库（绝不抓取下载中的半成品）；更久未完成的资源可在 115 App 的「云下载」里查看进度，完成后到影视库「补生成 STRM」即可。
6. 打开播放页：
   - `direct`：H.264/AAC 的 MP4/WebM 直接 302 跳转 115 CDN；
   - `remux`：仅封装转 fMP4（-c copy），CPU 占用极低；
   - `transcode`：硬件编码（NVENC > QSV > AMF），失败自动回退软件编码（libx264 + AAC），输出 fMP4 流；
   - 直通播放遇到 HDR / 杜比视界偏色时，三端都可开启「直通偏色时转码正色」（`libplacebo` 色调映射转 SDR）；
   - ISO 光盘镜像：先缓存至 `data/cache/iso/<id>.iso`（显示进度），再由 ffmpeg 以 `dvdvideo:` / `bluray:` 协议读取。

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

## 目录结构

```
main.go                 入口（flag: -addr, -data）
internal/store          配置与影视库 JSON 持久化
internal/pan115         115 API：扫码登录、账号、目录、分享转存、云下载（离线下载 offline.go）、M115 加密下载直链
internal/jying          jying.top 只读接口 + 标题匹配（Levenshtein + 年份 + 类型）
internal/tmdb           TMDB 客户端（支持专属 HTTP 代理）
internal/douban         豆瓣搜索 / 发现 / 移动页详情解析
internal/media          ffmpeg 探测、内置 ffmpeg/ffprobe 解压、硬件加速识别、编码参数构建、probe、ISO 判断
internal/media/bundled  Windows 构建内嵌的 ffmpeg.exe / ffprobe.exe（不入库，用 scripts/fetch-ffmpeg.sh 获取）
internal/server         HTTP 路由、设置、发现、资源查找与懒解析转存（resource.go）、云下载推送与监听（offline.go）、字幕代理与导入（subtitles.go）、播放/转码/ISO 缓存
web/                    内嵌前端（index.html / style.css / app.js，原生 JS SPA；player-core.js 共用播放内核、subtitles.js 三端字幕模块、device-shared.js 设备端共享功能页、mobile.js 手机版、tv.js TV 版、device.css 设备版样式）
android/                Android WebView 壳（AndroidManifest.xml、src/…/MainActivity.java、res/、build.sh 一键编出 APK）
scripts/                 辅助脚本（fetch-ffmpeg.sh：下载内置 ffmpeg.exe / ffprobe.exe）
```

## 依赖

- Go 1.25+（构建期）；运行期零外部依赖
- ffmpeg：**Windows 版已内置**到 `meta.exe`（通过 `go:embed` 打入 ffmpeg.exe + ffprobe.exe，启动时解压到 `<数据目录>/bin` 并优先使用，设置页无需填写路径）；Linux / macOS 构建不内嵌，需系统安装 ffmpeg（Docker 镜像已通过 apk 安装）。重新获取内置二进制：`bash scripts/fetch-ffmpeg.sh`（可用 `FFMPEG_SRC` 指定本机带硬件编码器的 ffmpeg.exe）

## 说明与限制（MVP）

- 115 实测流程（扫码 → 账号 → 转存 → 302 播放）需配置真实账号后才能端到端验证；本仓库不包含任何账号凭据。
- 聚影资源列表接口不返回真实分享链接，真实链接必须按资源单独调用 Access 换取；因此 MetaStream 在查找阶段完全不取链接（仅搜索 + 资源列表 2 次请求），把 Access 严格延后到用户点击复制 / 转存 / 云下载时按单条资源触发，并配合缓存、单飞与间隔限流保护账号。
- 豆瓣接口为非官方接口，若触发风控可能暂时不可用；此时请切到 TMDB 源。
- 播放进度保存在浏览器 localStorage；影视库记录保存在 `data/` 下的 JSON 文件，删除 `data/` 即重置。
