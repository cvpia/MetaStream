# ---------- 构建阶段：编译 Go 单二进制（前端通过 go:embed 内嵌） ----------
# SQLite 使用纯 Go 实现 modernc.org/sqlite，保持 CGO_ENABLED=0 静态编译
ARG TARGETOS
ARG TARGETARCH

FROM --platform=$BUILDPLATFORM golang:1.26-alpine AS build
ARG TARGETOS
ARG TARGETARCH
ARG GOPROXY=https://goproxy.cn,direct
ARG VERSION=dev
ENV GOPROXY=${GOPROXY}
WORKDIR /src
COPY go.mod go.sum ./
COPY third_party ./third_party
RUN go mod download
COPY main.go ./
COPY internal ./internal
COPY web ./web
RUN CGO_ENABLED=0 GOOS=${TARGETOS:-linux} GOARCH=${TARGETARCH:-amd64} go build -trimpath -ldflags="-s -w -X meta/internal/server.Version=${VERSION}" -o /out/meta .

# ---------- 运行阶段：alpine 最小体积，含 ffmpeg 与 Intel QSV/VAAPI/Vulkan 驱动 ----------
FROM alpine:3.20
ARG TARGETARCH
# 国内可传 --build-arg ALPINE_MIRROR=https://mirrors.aliyun.com 加速 apk
ARG ALPINE_MIRROR=https://dl-cdn.alpinelinux.org
ARG VERSION=dev
LABEL org.opencontainers.image.version="${VERSION}" \
      org.opencontainers.image.source="https://github.com/cvpia/MetaStream"
# ffmpeg 6.1 在 Alpine 编译了 libvpl(QSV) 与 libplacebo，但运行时需要对应的 GPU 运行时与驱动：
# - intel-media-driver: iHD VAAPI 驱动（Jasper Lake / N6005、Alder Lake-N / N100、Gen8+ 核显）
# - libva-intel-driver: i965 旧核显 VAAPI 驱动（Apollo Lake / Braswell 等老平台兜底）
# - intel-media-sdk: libvpl.so.2 加载的 /usr/lib/libmfxhw64.so.1 硬件运行时（自动带出 libmfx）
# - mesa-vulkan-intel + vulkan-loader: libplacebo Vulkan 色调映射所需的 Intel ANV 驱动
# - pciutils: 上报核显型号名称（lspci）
RUN sed -i "s#https://dl-cdn.alpinelinux.org#${ALPINE_MIRROR}#g" /etc/apk/repositories \
    && apk add --no-cache ffmpeg libdrm pciutils ca-certificates tzdata \
    && if [ "${TARGETARCH:-amd64}" = "amd64" ]; then \
         apk add --no-cache \
           intel-media-driver libva-intel-driver intel-media-sdk libva-utils \
           mesa-vulkan-intel vulkan-loader; \
       fi \
    && mkdir -p /app /data \
    && ln -s /data /app/data

WORKDIR /app
COPY --from=build /out/meta /app/meta

# 运行数据（meta.db SQLite 数据库 / strm / cache / iso）统一保存在 /data
VOLUME ["/data"]
EXPOSE 8080

ENTRYPOINT ["/app/meta"]
CMD ["-addr", ":8080", "-data", "/data"]
