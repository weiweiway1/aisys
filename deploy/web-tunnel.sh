#!/bin/sh
# 为已运行的网页创建临时公网 HTTPS 入口，不重建或重启业务服务。
set -eu

ORIGIN_URL="${ORIGIN_URL:-http://127.0.0.1:8081}"
CF_IMAGE="${CF_IMAGE:-cloudflare/cloudflared:latest}"
CF_PROTOCOL="${CF_PROTOCOL:-http2}"
CACHE_BIN="${XDG_CACHE_HOME:-$HOME/.cache}/aisys/cloudflared"

case "$ORIGIN_URL" in
  http://*|https://*) ;;
  *) echo '[web-tunnel] ORIGIN_URL 必须是 http:// 或 https:// 地址' >&2; exit 1 ;;
esac

# 默认连接本机网页，而不是默认路由的网关（通常是路由器）。
if command -v curl >/dev/null 2>&1; then
  if ! curl --noproxy '*' --connect-timeout 5 --max-time 10 --silent --show-error \
    --output /dev/null "$ORIGIN_URL"; then
    echo "[web-tunnel] 无法连接 $ORIGIN_URL，请在运行网页的机器执行，或设置 ORIGIN_URL。" >&2
    exit 1
  fi
fi

echo "[web-tunnel] origin=$ORIGIN_URL"
echo '[web-tunnel] 等待日志中的 https://….trycloudflare.com 公网地址；保持进程运行，Ctrl+C 停止。'

if command -v cloudflared >/dev/null 2>&1; then
  exec cloudflared tunnel --no-autoupdate --protocol "$CF_PROTOCOL" --url "$ORIGIN_URL"
elif [ -x "$CACHE_BIN" ]; then
  exec "$CACHE_BIN" tunnel --no-autoupdate --protocol "$CF_PROTOCOL" --url "$ORIGIN_URL"
else
  # Linux host 网络让容器中的 127.0.0.1 指向现有网页所在的宿主机。
  # 前台运行并自动删除，信号由 Docker 传递给 cloudflared。
  exec docker run --rm --network host "$CF_IMAGE" \
    tunnel --no-autoupdate --protocol "$CF_PROTOCOL" --url "$ORIGIN_URL"
fi
