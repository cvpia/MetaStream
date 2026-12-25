package main

import (
	"flag"
	"log"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"

	"meta/internal/server"
	"meta/internal/store"
)

func main() {
	dataDir := flag.String("data", "./data", "数据目录（配置、STRM、ISO 缓存）")
	addr := flag.String("addr", "", "监听地址，例如 :8080（留空则使用配置文件）")
	flag.Parse()

	abs, _ := filepath.Abs(*dataDir)
	st, err := store.Open(filepath.Join(abs, "config.json"))
	if err != nil {
		log.Fatalf("加载配置失败: %v", err)
	}
	cfg := st.Snapshot().Config
	listen := cfg.Listen
	if *addr != "" {
		listen = *addr
	}
	if listen == "" {
		listen = ":8080"
	}
	if _, err := os.Stat(*dataDir); err != nil {
		_ = os.MkdirAll(*dataDir, 0o755)
	}
	srv := server.New(st)
	log.Printf("MetaStream %s 已启动: %s  （数据目录 %s）", server.Version, displayURL(listen), abs)
	httpServer := &http.Server{Addr: listen, Handler: srv.Handler()}
	if err := httpServer.ListenAndServe(); err != nil && err != http.ErrServerClosed {
		log.Fatalf("服务启动失败: %v", err)
	}
}

// displayURL turns a listen address into a clickable URL for the startup log.
func displayURL(listen string) string {
	if strings.HasPrefix(listen, ":") {
		return "http://localhost" + listen
	}
	if host, port, ok := strings.Cut(listen, ":"); ok {
		if host == "0.0.0.0" || host == "[::]" || host == "::" {
			return "http://localhost:" + port
		}
		return "http://" + net.JoinHostPort(host, port)
	}
	return "http://localhost:" + listen
}
