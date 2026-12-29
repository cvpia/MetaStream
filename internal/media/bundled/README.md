# 内置 ffmpeg / ffprobe（Windows 构建）

`bundled_windows.go` 通过 `go:embed` 把本目录下的 `ffmpeg.exe.gz` 与 `ffprobe.exe.gz`
编进 `meta.exe`（压缩内嵌以减小分发体积），启动时解压出字节完全一致的 `ffmpeg.exe` /
`ffprobe.exe` 到 `<数据目录>/bin/` 并优先使用，因此设置页不再需要填写路径。

二进制体积较大（各约 170 MB），**不提交到 git**（见 `.gitignore`）。构建前用脚本获取：

```bash
bash scripts/fetch-ffmpeg.sh
```

脚本默认从 npmmirror 的 `ffmpeg-builds` 镜像下载静态完整版 gpl 构建 `9.1.0`（`win32-x64-gpl.tar.xz`），同时提取同版本的 `ffmpeg.exe` 与 `ffprobe.exe`。

要求 `ffmpeg` 带 `libplacebo`（HDR / 杜比视界色调映射必需）、`zscale`/`libzimg`、`libx264` 以及硬件编码器（NVENC / QSV / AMF），且 `ffprobe` 版本不能太旧（旧版识别不了 MP4 内的 TrueHD `mlpa` 音轨，会报 `codecName: ""` / `no decoder found for: none`）。

可用环境变量覆盖下载地址或指定本地压缩包：

```bash
FFMPEG_PKG_URL="https://example.com/ffmpeg-9.1.0-win32-x64-gpl.tar.xz" bash scripts/fetch-ffmpeg.sh
# 或
FFMPEG_ARCHIVE="/path/to/ffmpeg-9.1.0-win32-x64-gpl.tar.xz" bash scripts/fetch-ffmpeg.sh
```

Linux / macOS 构建不内嵌二进制（见 `bundled_other.go`），仍使用系统安装的 ffmpeg（Docker 镜像已通过 apk 安装）。
