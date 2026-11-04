# syntax=docker/dockerfile:1
# 前端：node 构建 vue-pure-admin dist，nginx 托管并反向代理 /api、/ws 到网关

FROM node:22-alpine AS build
WORKDIR /app

ENV COREPACK_NPM_REGISTRY=https://registry.npmmirror.com
ENV npm_config_registry=https://registry.npmmirror.com

RUN corepack enable
COPY aisys-web/package.json aisys-web/pnpm-lock.yaml aisys-web/pnpm-workspace.yaml ./
RUN echo "registry=https://registry.npmmirror.com" > .npmrc
RUN --mount=type=cache,target=/root/.local/share/pnpm/store pnpm install --frozen-lockfile
COPY aisys-web/ ./
RUN pnpm build

FROM nginx:1.27-alpine

# 使用阿里云镜像源（官方 CDN 的 community 仓库在国内常连不上，jq 在 community 中）
RUN sed -i 's/dl-cdn.alpinelinux.org/mirrors.aliyun.com/g' /etc/apk/repositories && \
    apk add --no-cache jq

COPY --from=build /app/dist /usr/share/nginx/html
COPY aisys-web/docker/docker-entrypoint.d/99-platform-config.sh /docker-entrypoint.d/99-platform-config.sh
RUN chmod +x /docker-entrypoint.d/99-platform-config.sh
ENV API_UPSTREAM=http://gateway:8080 \
    S3_UPSTREAM=http://seaweedfs:8333 \
    S3_SIGNED_HOST=seaweedfs:8333 \
    NGINX_ENVSUBST_FILTER="^(API_UPSTREAM|S3_UPSTREAM|S3_SIGNED_HOST)$"
COPY aisys-web/docker/default.conf.template /etc/nginx/templates/default.conf.template

EXPOSE 80
