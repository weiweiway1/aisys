# 前后端独立开发与部署

## 局域网外访问（已有网页服务，无需重新构建）

`192.168.50.114` 是私有地址，公网设备无法直接路由到它。可以使用项目已有的 Cloudflare Tunnel，将公网 HTTPS 入口转发到前端 Nginx。浏览器仍通过该入口访问 API，无需单独公开 Java 微服务。

### 临时分享：生成公网链接

如果当前网页通过本项目完整 Compose 运行，在仓库根目录执行：

```bash
# 只启动隧道，不重建、不重启 web 或后端
docker compose -f deploy/docker-compose.yml --profile tunnel up -d --no-deps web-tunnel
docker compose -f deploy/docker-compose.yml logs -f web-tunnel
```

日志会显示 `https://随机名称.trycloudflare.com`，局域网外设备使用这个 HTTPS 地址访问。必须等日志显示隧道连接成功，再用手机关闭 Wi-Fi、切换移动网络验证。退出日志查看不会停止容器。

如果网页通过其他方式运行，则在网页所在的 Linux 机器执行：

```bash
sh deploy/web-tunnel.sh
# 或显式指定隧道进程能够访问的网页地址
ORIGIN_URL=http://192.168.50.114:8081 sh deploy/web-tunnel.sh
```

脚本优先使用已安装的 `cloudflared`，否则使用 Docker 运行隧道，需要当前账号有 Docker 权限。它不启动业务服务，默认转发 `http://127.0.0.1:8081`，并保持前台运行；Ctrl+C 停止隧道。原先脚本误用默认路由网关作为网页地址，现已修正。

停止 Compose 隧道：

```bash
docker compose -f deploy/docker-compose.yml --profile tunnel stop web-tunnel
```

临时链接重启后会变化，适合演示。Quick Tunnel 官方限制为最多 200 个并发请求、不支持 SSE；公网大文件上传还需验证 Cloudflare 的请求体大小限制，不能仅凭源站 Nginx 的 2GB 设置判断可用。

### 生成了临时网址，但浏览器打不开

先保持隧道终端运行，并使用本次生成的完整 HTTPS 地址。日志出现网址只表示已分配域名；`Registered tunnel connection ... protocol=http2` 才表示连接器已连接。

如果日志中的 UDP/QUIC 检查失败，但 TCP/HTTP2 检查通过、隧道已注册，则继续使用脚本默认的 `http2`。ICMP/ping 权限警告不影响网页 HTTP 转发。

在运行隧道的服务器上检查（替换为本次生成的网址）：

```bash
curl --noproxy '*' -I --connect-timeout 10 --max-time 30 http://127.0.0.1:8081/
curl --noproxy '*' -I --connect-timeout 10 --max-time 30 https://本次名称.trycloudflare.com/
```

- 本地与公网均为 200，但其他设备打不开：在访问设备上检查具体错误；用手机移动网络对比，排查设备的 DNS、代理及当前网络到该域名的连通性。服务器测试通过并不保证所有外部网络都可访问。
- 公网返回 1033：检查隧道进程是否仍在运行，以及是否使用了重启前的旧域名。
- 公网返回 502：检查 `ORIGIN_URL` 对应的网页服务；隧道连通不等于源站连通。
- HTML 返回 200 但页面空白或一直加载：在浏览器开发者工具的 Network 中检查 JS、CSS 和接口请求。
- 未登录时访问受保护接口返回 401 属于正常鉴权行为，应通过登录页面登录。

### 长期使用：固定域名

需要 Cloudflare 账号及可配置的域名。在 Cloudflare 创建正式 Tunnel，将应用的公网域名（例如 `aisys.example.com`）映射到：

- 宿主机运行 cloudflared：`http://127.0.0.1:8081`。
- cloudflared 与 web 在同一 Docker 网络：`http://web:80`。

按控制台提供的命令安装并保持连接器运行。固定域名的配置依赖你的域名和账号，临时隧道不能自动变成固定域名入口。如果已有公网服务器，也可使用该服务器配合 FRP 和 HTTPS 反向代理。

Cloudflare Tunnel 由本机向外建立连接，无需路由器端口映射或公网 IP；运行环境必须能连接 Cloudflare 隧道网络。收到 502 时，检查连接器到网页的地址；隧道一直连接失败时，检查服务器出站网络。

官方参考：[Quick Tunnel 使用与限制](https://developers.cloudflare.com/cloudflare-one/networks/connectors/cloudflare-tunnel/do-more-with-tunnels/trycloudflare/)、[正式 Tunnel 配置](https://developers.cloudflare.com/tunnel/get-started/)。

## 访问链路

```text
其他设备的浏览器 → 服务器:8081 → 前端 Nginx
                                ├─ /          → Vue 静态页面
                                ├─ /api/      → Gateway:8080 → 各微服务
                                ├─ /ws/       → Gateway:8080
                                └─ /s3-upload/ → SeaweedFS:8333
```

源码保留现有微服务目录。Java 构建不依赖前端；`aisys-web/` 包含前端构建及运行所需文件，可单独复制、构建和部署。前端更新无需重建 Java 服务。

以下命令均从仓库根目录执行。默认完整部署入口保持 `deploy/docker-compose.yml`，支持原有 `web-tunnel` profile。Compose 需要 2.20 或以上版本（使用 include）。

## 完整部署

```bash
docker compose -f deploy/docker-compose.yml up -d --build
docker compose -f deploy/docker-compose.yml ps
# 仅更新前端
docker compose -f deploy/docker-compose.yml up -d --build --no-deps web
```

网页地址为 `http://服务器IP:8081`，端口发布到所有网卡。同局域网设备不要使用 `localhost`，它指向设备自身。前端使用相对接口路径，登录、文件下载等会通过同一入口访问后端。

## 前后端分别运行

### 后端服务器

```bash
docker compose -f deploy/compose.backend.yml up -d --build
```

此入口只包含基础设施、Java 微服务及 Agent，不构建或启动 Vue 前端。网关端口 8080、对象存储端口 8333 需要能从前端服务器访问。

### 前端服务器

后端在同一宿主机时，可直接运行：

```bash
docker compose -f deploy/compose.frontend.yml up -d --build
```

前端默认通过 `host.docker.internal` 连接宿主机的 8080 和 8333。后端在另一台服务器时：

```bash
API_UPSTREAM=http://192.168.50.114:8080 \
S3_UPSTREAM=http://192.168.50.114:8333 \
docker compose -f deploy/compose.frontend.yml up -d --build
```

将 IP 替换为实际后端地址。也可将配置写入 `deploy/.env`。`WEB_PORT` 控制前端对外端口，默认 8081。`API_UPSTREAM`、`S3_UPSTREAM` 为包含协议、不带路径或末尾斜杠的地址，在容器启动时注入，无需为修改后端地址重新打包前端。

`S3_SIGNED_HOST` 默认 `seaweedfs:8333`，必须与后端 S3 预签名 URL 中的 Host 一致。它用于保持上传签名有效，不必等于前端连接对象存储的网络地址。

完整部署与独立前端部署是两种运行方式，默认都会使用宿主机 8081 端口，应选择一种。完整部署中的前端固定使用同一 Compose 网络内的 `gateway` 和 `seaweedfs`。

### 仅用前端目录构建镜像

```bash
docker build -t aisys-web:local aisys-web
docker run -d --name aisys-web -p 8081:80 \
  -e API_UPSTREAM=http://192.168.50.114:8080 \
  -e S3_UPSTREAM=http://192.168.50.114:8333 \
  aisys-web:local
```

## 前端开发

需要 Node.js >=22.22.1、pnpm >=11：

```bash
cd aisys-web
pnpm install --frozen-lockfile
pnpm dev
```

开发服务器监听 `0.0.0.0:5173`，其他设备访问 `http://开发机IP:5173`。端口从 8848 改为 5173，避免与 Nacos 冲突。

默认 API 转发到开发机的 `localhost:8080`。可创建 `aisys-web/.env.development.local`：

```dotenv
VITE_API_TARGET=http://192.168.50.114:8080
VITE_S3_TARGET=http://192.168.50.114:8333
VITE_S3_SIGNED_HOST=seaweedfs:8333
```

修改后重启开发服务器。开发环境同时代理 API、WebSocket 和模型大文件上传。`public/platform-config.json` 提供页面默认配置；容器启动时仍支持原有 `WEB_*` 页面设置。

## 排查访问问题

- 无法连接网页：检查 `docker compose ... ps`、宿主机 TCP 8081 是否放行，以及设备网络是否互通。
- 网页可打开但接口返回 502：检查网关启动状态、`API_UPSTREAM` 地址和前端到后端的网络连接。
- 上传签名失败：检查 `S3_SIGNED_HOST` 是否与后端预签名 URL 的 Host 一致。
- 当前账号无权连接 Docker socket：使用已有 Docker 权限的账号执行上述部署命令。
