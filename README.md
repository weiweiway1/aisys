# aisys 模型评测平台

Vue 前端位于 `aisys-web/`，Java 后端由根目录 Maven 工程下的各微服务组成，执行 Agent 位于 `aisys-agent/`。各微服务目录保持独立。

## 让其他设备访问网页

在项目根目录启动（需要 Docker Engine 和 Docker Compose 2.20+）：

```bash
docker compose -f deploy/docker-compose.yml up -d --build
```

同一局域网的电脑或手机访问 `http://服务器IP:8081`。本次检查到这台服务器的局域网 IP 为 `192.168.50.114`，对应 `http://192.168.50.114:8081`；IP 变化后需使用新地址。服务器防火墙需允许 TCP 8081，设备之间需网络互通。局域网外访问可启动已有公网隧道（不重新构建）：

```bash
docker compose -f deploy/docker-compose.yml --profile tunnel up -d --no-deps web-tunnel
docker compose -f deploy/docker-compose.yml logs -f web-tunnel
```

使用日志中的 `https://随机名称.trycloudflare.com` 访问。

浏览器的 API、WebSocket、上传请求都发给前端地址，由 Nginx 转发至后端，客户端无需配置后端地址。

详见 [前后端独立开发与部署](docs/frontend-backend-deployment.md)。
