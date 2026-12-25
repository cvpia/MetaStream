# Meta — 115 网盘 302 影视中心 (MVP)

纯 Go 标准库实现的单文件 Web 影视应用：MoviePilot 风格发现页（TMDB / 豆瓣），对接 [jying.top](https://www.jying.top) 资源站，115 分享转存 → 生成 STRM → 302 直链播放，全格式（含 ISO）硬件加速转码。

## 快速开始

```bash
go build -o meta.exe .
./meta.exe -addr 127.0.0.1:8080 -data ./data
```

打开 http://127.0.0.1:8080 ，首页即发现页（`#/discover`）。

### 首次配置（系统设置 → 共 5 个标签页）

| 页面 | 说明 |
| --- | --- |
| 外观 | 深色 / 浅色 / 跟随系统，自定义主题色（默认 `#00c8a0`） |
| 115 账号 | 扫码登录（自动保存 Cookie），展示头像、昵称、容量、到期时间（不显示手机号）；也可手动粘贴 Cookie |
| 数据源 | 聚影 `www.jying.top` 个人 API Key（带测试）、TMDB API Key / Access Token / 专属代理 / 语言 / 地址（带 Ping 测试）；豆瓣源不走代理 |
| 播放 | ffmpeg / ffprobe 路径、编码器（自动 / nvenc / qsv / amf / libx264）、画质、STRM 目录、缓存目录、外网访问地址；一键硬件检测（只识别独显与核显，过滤虚拟显卡） |
| 关于 | 版本与运行状态 |

## 核心流程

1. 在「发现」页按 TMDB / 豆瓣来源浏览电影、电视剧、动漫等分类，支持搜索与筛选。
2. 点击海报进入详情页 → 「找资源」：调用 jying.top 只读 API 搜索同名条目，聚合出所有 115 分享链接。
3. 点击「转存并播放」：校验 115 Cookie → 解析分享快照 → 在挂载目录（默认 `MetaStream/<标题>`）建文件夹 → 转存 → 递归列出视频文件 → 写入 STRM（`data/strm/...`）→ 进入影视库。
4. 打开播放页：
   - `direct`：H.264/AAC 的 MP4/WebM 直接 302 跳转 115 CDN；
   - `remux`：仅封装转 fMP4（-c copy），CPU 占用极低；
   - `transcode`：硬件编码（NVENC > QSV > AMF），失败自动回退软件编码（libx264 + AAC），输出 fMP4 流；
   - ISO 光盘镜像：先缓存至 `data/cache/iso/<id>.iso`（显示进度），再由 ffmpeg 以 `dvdvideo:` / `bluray:` 协议读取。

## 目录结构

```
main.go                 入口（flag: -addr, -data）
internal/store          配置与影视库 JSON 持久化
internal/pan115         115 API：扫码登录、账号、目录、分享转存、M115 加密下载直链
internal/jying          jying.top 只读接口 + 标题匹配（Levenshtein + 年份 + 类型）
internal/tmdb           TMDB 客户端（支持专属 HTTP 代理）
internal/douban         豆瓣搜索 / 发现 / 移动页详情解析
internal/media          ffmpeg 探测、硬件加速识别、编码参数构建、probe、ISO 判断
internal/server         HTTP 路由、设置、发现、资源转存、播放/转码/ISO 缓存
web/                    内嵌前端（index.html / style.css / app.js，原生 JS SPA）
```

## 依赖

- Go 1.25+（构建期）；运行期零外部依赖
- ffmpeg（建议 7.x+ 带 dvdvideo/libbluray 的构建），可在设置页指定路径，或用默认搜索

## 说明与限制（MVP）

- 115 实测流程（扫码 → 账号 → 转存 → 302 播放）需配置真实账号后才能端到端验证；本仓库不包含任何账号凭据。
- 豆瓣接口为非官方接口，若触发风控可能暂时不可用；此时请切到 TMDB 源。
- 播放进度保存在浏览器 localStorage；影视库记录保存在 `data/` 下的 JSON 文件，删除 `data/` 即重置。
