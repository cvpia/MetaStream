# syntax=docker/dockerfile:1

# ---------- 构建阶段：编译 Go 单二进制（前端通过 go:embed 内嵌） ----------
FROM golang:1.25-alpine AS build
WORKDIR /src
COPY go.mod ./
COPY main.go ./
COPY internal ./internal
COPY web ./web
RUN CGO_ENABLED=0 GOOS=linux go build -trimpath -ldflags="-s -w" -o /out/meta .

# ---------- 运行阶段：alpine 最小体积，仅含 ffmpeg ----------
FROM alpine:3.20
RUN sed -i 's#https://dl-cdn.alpinelinux.org#https://mirrors.aliyun.com#g' /etc/apk/repositories \
    && apk add --no-cache ffmpeg ca-certificates tzdata \
    && mkdir -p /app /data \
    && ln -s /data /app/data

WORKDIR /app
COPY --from=build /out/meta /app/meta

# 运行数据（config.json / strm / cache / iso）统一保存在 /data
VOLUME ["/data"]
EXPOSE 8080

ENTRYPOINT ["/app/meta"]
CMD ["-addr", ":8080", "-data", "/data"]
