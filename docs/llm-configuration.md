# 评测报告大模型配置

模型配置分为两个文件：

| 文件 | 内容 | 修改后如何生效（在 `deploy/` 目录执行） |
| --- | --- | --- |
| `deploy/config/llm.yml` | 模型列表顺序、地址、模型名、超时、启用状态、token 上限 | `docker compose restart evaluation` |
| `deploy/.env` | 各模型服务的真实 API Key | `docker compose up -d --no-deps --no-build evaluation` |

所有模型参数直接在 `llm.yml` 中填写，只有 `api-key` 字段引用 `.env`。`application.yml` 和 Compose 中不再重复配置模型参数。

## 外部配置如何加载

Compose 将宿主机 `deploy/config/` 整个目录只读挂载到容器 `/app/config/`，并设置：

```yaml
SPRING_CONFIG_ADDITIONAL_LOCATION: file:/app/config/llm.yml
```

Spring Boot 在启动时读取这个文件；`additional-location` 保留 jar 中原有的数据库、MQ 等配置，见 [Spring Boot 外部配置文档](https://docs.spring.io/spring-boot/reference/features/external-config.html)。文件修改后需要重启服务，不会自动热加载。

`.env` 由 Compose 读取并将 API Key 注入 evaluation 容器，Spring 再解析 `llm.yml` 中的 `${OPENROUTER_API_KEY:}` 等占位符。Spring 本身不会自动读取 `.env`。

## 当前模型顺序与切换逻辑

`aisys.llm.providers` 按从上到下的顺序尝试：

1. 本地 `Qwen/Qwen2.5-7B-Instruct`，超时 600 秒。
2. OpenRouter `google/gemma-4-26b-a4b-it:free`，超时 300 秒。
3. 硅基流动 `XingChenAGI/Xing4.0-29B`，超时 120 秒，未填 Key 时跳过。

`enabled: false` 会跳过该项。云端项设置了 `require-api-key: true`，Key 留空也会跳过。每项只调用一次；连接失败、请求超时、非 200 状态（含 401 / 429 / 5xx）、错误响应、无效 JSON 或空正文都会尝试下一项，成功后立即返回。

每次新报告都会从列表第一项重新开始。全部失败后返回失败摘要；报告保存供应商返回的实际模型名，缺失时保存配置的模型名。实现位于 `aisys-evaluation/src/main/java/com/aisys/evaluation/client/LlmClient.java`。

这是调用层切换，不会提前检测 GPU 占用。已知本地模型无法放入 GPU 时，在 `llm.yml` 的 `local-qwen` 项中将 `enabled` 改为 `false`。如果希望先尝试本地、太慢再转云端，可将该项的 `timeout-seconds` 改小，例如 `30`。整体等待时间可能累加，客户端超时也不保证本地服务已停止后台生成。

## 本地模型接口

本地接口依据 `/data/wsy/llm/本地大模型部署与HTTP接口学习文档.md` 配置。模型由 Python / Transformers 在 GPU 上推理，提供非流式 Chat Completions 接口，当前配置为：

```yaml
      - name: local-qwen
        enabled: true
        url: http://host.docker.internal:1202/v1/chat/completions
        api-key: ${LLM_API_KEY:}
        model: Qwen/Qwen2.5-7B-Instruct
        timeout-seconds: 600
        max-tokens: 8192
```

`host.docker.internal` 通过现有 Compose 的 `host-gateway` 指向宿主机，模型服务需要在同一宿主机监听 `0.0.0.0:1202`。容器中的 `127.0.0.1` 指向容器自身。如果 evaluation 部署在另一台机器，直接在 `llm.yml` 修改 URL，文档记录的模型机局域网地址为 `192.168.50.114`。

本地服务无需 Key。按部署文档将客户端超时设为 600 秒，以容纳服务端约 540 秒的生成时限。模型未启动、显存加载失败导致接口不可用，或服务忙碌返回 429 时，会尝试云端备选。

## API Key

`deploy/.env` 仅保留以下变量，真实 Key 不写入 YAML 或提交 Git：

```dotenv
LLM_API_KEY=
OPENROUTER_API_KEY=填写自己的Key
SILICONFLOW_API_KEY=
```

当前本地服务无需鉴权，`LLM_API_KEY` 留空。OpenRouter 使用指定的 [Gemma 免费模型](https://openrouter.ai/google/gemma-4-26b-a4b-it:free)，受[免费调用额度](https://openrouter.ai/docs/api_reference/limits)限制。硅基流动作为可选的后续备选，价格及型号以[官方价格页](https://www.siliconflow.cn/pricing)为准。

## 添加或修改模型

换顺序时移动 `llm.yml` 中整个模型项；换模型时修改该项的 `model`；换接口时修改 `url`。无需修改 `.env` 或 Compose。

添加新服务时，在 `aisys.llm.providers` 后追加：

```yaml
      - name: another-provider
        enabled: true
        url: https://example.com/v1
        api-key: ${ANOTHER_LLM_API_KEY:}
        require-api-key: true
        model: 模型ID
        timeout-seconds: 120
        max-tokens: 8192
```

如果使用新的 Key 变量，还需在 `.env` 填入 Key，并在 Compose 的 evaluation `environment` 中增加 `ANOTHER_LLM_API_KEY: ${ANOTHER_LLM_API_KEY:-}`。同一供应商的多个模型可以引用同一个 Key 变量。

客户端支持 Ollama `/api/generate` 和 OpenAI 兼容 Chat Completions；其他协议需要额外适配。URL 可填服务根地址、以 `/v1` 结尾的地址或完整 `/chat/completions` 地址。

## 首次部署与后续生效方式

模型列表和切换逻辑涉及 Java 代码，首次部署新版时，从 `deploy/` 执行一次：

```bash
docker compose up -d --no-deps --build evaluation
```

之后修改 `llm.yml` 只需重启 evaluation；修改 Key 需执行表格中的 `up --no-build` 命令重建容器，因为 `restart` 不会更新容器环境变量。两种日常修改都无需重新编译。以上命令只操作 evaluation，要求其依赖服务已在运行。

直接运行 jar 时，显式指定同一份外部列表：

```bash
java -jar aisys-evaluation.jar --spring.config.additional-location=file:/绝对路径/llm.yml
```

此时列表引用的 API Key 需要在启动进程的环境中提供。
