package main

import (
	"flag"
	"log"
	"net/http"
	"os"
	"path/filepath"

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
	log.Printf("MetaStream %s 已启动: http://localhost%s  （数据目录 %s）", server.Version, listen, abs)
	httpServer := &http.Server{Addr: listen, Handler: srv.Handler()}
	if err := httpServer.ListenAndServe(); err != nil && err != http.ErrServerClosed {
		log.Fatalf("服务启动失败: %v", err)
	}
}
