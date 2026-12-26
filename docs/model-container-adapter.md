# 模型容器适配指南

本文说明如何将已有模型接入 AISYS 的训练与评测流程。一个模型版本交付为一个可由 `docker load` 加载的镜像 tar，容器以 `run.py` 为入口，通过环境变量接收任务，通过标准输出上的 JSONL 回传进度、日志和结果。

**适配原则：平台相关逻辑集中在 `run.py`；原模型只开放必要的参数、路径和回调接口；复用原有算法实现；Docker 镜像封装运行环境和权重。**

本文按 2026-11-04 的工作区代码核对；五个模型的 CPU/GPU、进度与指标验证记录见 [本轮验证清单](validation/five-models-decoupling-2026-11-04.json)。下文明确区分“新适配器应遵守的约定”和“当前平台已有的行为与限制”；推荐约定并不表示旧模型容器已全部实现。

## 1. 一个模型到底需要改什么

| 部分 | 必要改动 | 改动边界 |
|---|---|---|
| `run.py` | 读取环境变量、校验输入、选择任务、调用原模型、输出 JSONL、处理异常 | 集中处理平台协议，不复制一套训练循环或指标算法 |
| 原脚本的调用入口 | 如果只有 `main()`，提取可传参数的训练／评测函数，保留原命令行入口 | 参数传递方式变化，原计算流程保持一致 |
| 数据及输出路径 | 接收数据根目录、checkpoint 和输出目录，消除运行时对原机器路径的依赖 | 源码、只读权重、输入数据、可写产物分别定位 |
| 过程指标接口 | 复用框架回调；没有回调时，在现有 epoch／批次完成处调用可选回调 | 传出已经计算的指标，不改变反向传播、优化器或模型选择方式 |
| 打包文件 | 新增 `Dockerfile`、依赖清单、`.dockerignore`；构建脚本可选 | 打入源码、配置、运行依赖和必需权重 |

网络结构、损失函数、优化器、数据增强、归一化、标签顺序、预测后处理和指标定义，都属于原算法。适配时保留其语义。发现算法问题时单独记录和修复，避免把适配后的结果变化混入平台接入工作。

已有模型如果具备参数接口和回调，通常只需要新增 `run.py` 与打包文件。存在硬编码路径或只有命令行入口时，允许对原代码做上述最小接口调整；不承诺所有模型都能做到原源码零修改。

推荐实施顺序：核对原模型运行结果 → 开放路径及回调接口 → 编写 `run.py` → 封装镜像 → 本地真实样本验证 → 导出 tar → 平台人工上传验收。

## 2. 当前平台如何执行容器

```text
选择模型版本和数据集版本，发起训练或评测
  → 服务下发镜像、数据集和任务信息
  → Agent 下载镜像 tar，docker load（同名镜像已存在时跳过）
  → 下载并解压数据集，选择实际挂载目录
  → docker run：挂载数据、挂载 /output、注入环境变量
  → run.py 调用原模型，向 stdout 输出 JSONL
  → Agent / Resource 转发日志、指标和最终结果
  → 训练任务另行上传最佳权重
  → 清理任务临时目录
```

平台提供调度、挂载和结果转发；模型容器负责理解自己的数据格式、模型配置和 checkpoint。平台不会因 `AISYS_DATASET_FORMAT=csv` 就自动完成窗口切分、归一化或标签转换。

### 2.1 环境变量

| 变量 | 入口脚本的处理方式 | 当前来源与注意事项 |
|---|---|---|
| `AISYS_TASK` | 支持 `train`、`eval`，其他值明确失败 | Agent 注入；未指定时 Agent 默认 `train` |
| `AISYS_DATASET_DIR` | 读取实际挂载目录，默认 `/data/dataset` | Agent 注入；完整结构需显式启用 `datasetMount=root` |
| `AISYS_DATASET_MOUNT` | `root` 为完整目录，未指定或 `legacy` 保留旧行为 | 评测服务读取模型版本 `config.datasetMount`，经 Resource 的 `env` 传到 Agent／容器 |
| `AISYS_EVAL_SPLIT` | 明确评测 `test` 或 `val`；缺失分区失败 | 评测服务读取 `config.evalSplit`；须同时指定 `datasetMount=root` |
| `AISYS_ZIP_FILENAME_ENCODING` | 仅在已确认的 GBK/GB18030 归档上使用 `gb18030` | 评测服务读取 `config.zipFilenameEncoding`；Agent 解码 ZIP 名称，未配置时拒绝非 UTF-8 且无 Unicode 元信息的名称 |
| `AISYS_OUTPUT_DIR` | 所有本次运行产物写入此目录，默认 `/output` | Agent 注入可写挂载 |
| `AISYS_HYPERPARAMS` | 缺省按 `{}` 处理；出现时必须是合法 JSON 对象 | 训练服务传入任务超参数；当前评测消息没有同等的超参数注入，评测需有镜像内默认配置 |
| `AISYS_DATASET_FORMAT` | 作为提示，结合实际文件结构校验 | 可能是 `imagenet`、`csv`，也可能是 `split` 或由评测存储路径推导出的 `zip` 等后缀，不能作为唯一判据 |
| `AISYS_TASK_ID` | 可选日志字段，缺省允许为空 | 当前标准下发链路未保证注入；容器不得依赖它才能启动 |

模型版本 `config` 仅显式支持 `imageName`、`datasetMount`、`evalSplit`、`zipFilenameEncoding`；后三项由评测服务构造 `env` 传递，不将任意自定义字段注入容器。训练服务也会读取这几项版本配置并传给 Agent；即使 containerSpec 已含镜像名也必须读取。训练资源申请 GPU 时默认注入 AISYS_DEVICE=cuda:0，否则注入 cpu，显式 device 超参数仍优先。原训练配置、评测配置应随镜像打包；入口只覆盖明确支持的参数。

每个适配器需要列明支持的参数、类型、默认值及训练／评测适用范围，例如 `epochs`、`batch_size`、`learning_rate`、`device`。字段别名只在入口转换一次。非法值应报错；修改类别数、输入通道等与 checkpoint 不兼容的参数必须校验。不要为了接入而统一改成另一套算法默认值。

### 2.2 数据挂载的实际行为

当前 `executor.go` 会解压 zip、tar、tar.gz；非归档文件会保存成挂载目录下的 `dataset` 文件，原文件名和扩展名不一定保留。解压后不会自动剥去外层目录。

未配置 `datasetMount` 或使用 `legacy` 时，Agent 只检查解压根目录直属的 `train`、`val`、`test`。其中至少两个目录非空时，会选中一个分区作为挂载根目录：

| 情况 | 容器实际看到的内容 | 挂载权限 |
|---|---|---|
| 顶层满足上述分区条件，任务为 train | 优先选择 `train/`；缺失时不应依赖兜底选择顺序 | 读写 |
| 顶层满足上述分区条件，任务为 eval | 按 `val → test → train` 顺序选择可用目录 | 读写 |
| 未满足上述条件，包括外层包装目录、`data/train` 布局 | 整个解压根目录 | 只读 |

**因此，`AISYS_TASK=eval` 不等于必然评测 test；容器也无法访问未被挂载的兄弟分区或根目录元信息。** 不要把单个 train 分区重新切分后当作原始验证集，也不要把同一批数据同时当作训练和测试数据。

需要完整分区的新评测模型版本显式配置：

```json
{
  "imageName": "yolo:v1-fix1",
  "datasetMount": "root",
  "evalSplit": "test",
  "zipFilenameEncoding": "gb18030"
}
```

`root` 模式只读挂载整个解压根目录，不选择子分区，也不自动剥去包装目录。UTF-8 数据包省略 `zipFilenameEncoding`；ZIP 中有效的 UTF-8 标志和 Unicode Path 扩展优先，未标记名称使用显式声明的 GB18030 编码。解码后校验路径越界、符号链接、重名；下载、解压、CRC 和写入错误立即终止任务，不再继续启动模型。

YOLO 修复入口要求根目录直接包含 `train/` 和所选 `test/`（或显式 `val/`），核对分区类别与 checkpoint 标签顺序，缺失分区、扁平目录、外层包装目录或损坏图片均失败。评测图片复制到 `/output/eval_dataset_*`，缓存和框架可能执行的图片修复写入副本；未参与评测的分区通过链接提供类别元信息。每次运行核对框架加载的文件/标签清单及实际处理样本数，防止静默丢图。容器默认权重为 `/opt/aisys/weights/best.pt`，本地验证可显式设置 `AISYS_WEIGHTS`；该变量不会从任意模型配置自动下发。

旧版本的挂载约定保持不变；只有启用 `datasetMount=root` 的版本采用完整目录模式。其他适配器自行声明可接受的布局和缓存策略，不能推断平台会自动完成分区解析。

### 2.3 图像和时序的数据含义

| 类型 | 本批模型所需内容 | 必须保留的算法约定 |
|---|---|---|
| 图像分类 | 分区下按类别建目录的真实图片 | 图像尺寸、颜色处理、标准化以及 checkpoint 中的类别顺序 |
| 时序分类 | 一个 CSV 文件对应一条窗口样本，路径提供 normal/fault 标签 | `value` 列、2048 点窗口、normal=0/fault=1、原预处理及归一化配置 |

这些是本批模型的数据要求，不是平台对所有 `csv` 的统一定义。其他模型若采用“每行一条样本”，需自行提供相应读取器和说明。

时序数据推荐上传 zip：当前平台的时序预览按 zip 内的 CSV/TSV 条目识别样本，而 Agent 能解压更多归档类型。只打包真实样本及必要元信息，避免把 `backup/`、分区索引等辅助 CSV 混入归档，被预览服务统计为信号样本。

数据缺失、格式错误、窗口长度错误或类别不匹配时，正式任务必须失败。合成数据只能用于明确标识的演示测试，不能自动替代真实数据进入正式评测或排行榜。

## 3. 路径、配置和权重的边界

推荐容器布局：

```text
/opt/aisys/
├── run.py
├── src/                 # 原算法与最小接口封装
├── configs/             # 模型、训练、评测默认配置
└── weights/             # 已训练权重、必要初始权重、标签及预处理元信息
/data/dataset/           # 外部输入；代码按只读方式使用
/output/                # 本次任务的可写产物
├── best.pt              # 示例名；可使用原框架的 best.pth 等格式
├── metrics.json
├── predictions.csv
└── logs/
```

- 以脚本位置定位镜像内源码、配置和权重；以环境变量定位输入与输出，避免依赖当前工作目录。
- 原代码中的 `project_path()` 等函数如果把输出限制在源码目录，应分离“资源路径”和“输出路径”接口。只允许预期的挂载根目录，不必取消所有路径检查。
- checkpoint 中旧机器的数据路径需要在运行时覆盖；模型结构、类别映射、归一化参数等仍按原模型规则读取。
- 所有新生成的配置、缓存、checkpoint、预测、报告和 history 都写入输出目录或临时目录；不能继续写原资产包中的 `outputs/`、`history/`。
- `train` 的初始化来源要明确：从原初始权重训练、从已有模型微调、恢复完整训练状态是不同操作。按原模型语义实现，不因为发现 `best.pt` 就自动改变训练方式。
- `eval` 使用明确指定的已训练权重，默认可加载镜像内的最佳权重。缺失或结构不匹配时失败，不能降级为随机初始化。

每个新任务有独立的输出目录。平台当前不会自动把上一次训练的最佳权重挂到下一次评测的 `/output`。本地复用输出目录只是测试方法；平台上需要下载训练权重、按原格式重新封入新版本镜像后评测，或另行实现明确的权重传递功能。

## 4. JSONL 输出协议

stdout 每行输出一个完整 JSON 对象，立即 flush。普通文本会作为日志处理；框架的进度条应关闭或改为普通换行输出。`run.py` 负责发终态，原算法函数返回结果即可。

### 4.1 四种事件

```jsonl
{"type":"status","status":"running","progress":1}
{"type":"log","level":"INFO","step":1,"message":"开始第 1 个 epoch"}
{"type":"metric","step":1,"total":5,"progress":20,"metrics":{"train_loss":0.42,"val_accuracy":0.79}}
{"type":"result","status":"completed","progress":100,"result":{"metrics":{"accuracy":0.79,"f1":0.80},"sampleCount":2000,"weights":"/output/best.pt"}}
```

上面是事件形状示例，数值不代表任何模型的实测结果。失败分支使用：

```jsonl
{"type":"result","status":"failed","progress":100,"error":"数据集中缺少约定的 test 分区"}
```

| 事件 | 新适配器约定 |
|---|---|
| `status` | 携带 status、progress；运行中使用 running |
| `log` | 携带 level、message；step 可选 |
| `metric` | 携带 step、metrics；建议提供 total 和 progress；曲线使用稳定的标量指标名 |
| `result` | 正常退出或可捕获异常时恰好一次；成功带 result，失败带 error |

进度在 0–100 之间单调增长，运行中保持小于 100，完成或失败终态为 100。回调使用一致的 step 定义，不能在不同阶段重置后让同一条曲线倒退。

训练每个 epoch 上报已有指标，评测按批次或适当间隔上报进度。当前训练服务对同一 step 的高频指标按 15 秒窗口降采样，不同 step 始终分别保留；不要通过额外 sleep 改变模型运行时间来凑曲线点数。

### 4.2 必须遵守的当前实现限制

1. Agent 先解析完整 JSONL，再将日志 `message` 限制为 2000 个 Unicode 字符。结果帧不能拆行；序列化后的最终结果上限为 48 KiB，超限明确失败，避免 WebSocket 超限断开。最终结果应保持精简，不利用上限承载大型数据。
2. 指标使用有限标量；tensor／NumPy 标量转为 Python 数值，禁止 NaN、Infinity。长数组、逐样本预测和混淆矩阵写文件，不混入 `result.metrics`。
3. 失败发送 `result:failed`，并非零退出；简短原因同时写 stderr。Agent 在进程结束后综合模型终态、读取错误、退出码和 stderr：失败结果即使退出码为 0 也失败，成功结果后非零退出仍失败，缺失 result 终态同样失败。早期失败不会被后续 completed 覆盖。
4. 最终指标必须通过 `result.metrics` 回传，不能只写 `metrics.json`。YOLO 的 `top1_acc`／`top5_acc` 映射框架的 `metrics/accuracy_top1`／`metrics/accuracy_top5`，不从混淆矩阵推算 Top-5，不将耗时充当准确率。
5. 专用样本数字段为 `result.sampleCount`，与 `metrics` 同层；Resource 兼容 `data.result.result` 和 `data.result` 两种包装，并在同一结果层读取 `sampleCount`、`categoryScores`、`detailPath`。保留旧的 `data.sampleCount` 等顶层兜底。失败终态不提取分数。容器本地文件路径仍不能冒充已持久化的 `detailPath`。

### 4.3 输出文件不等于平台已经保存

| 内容 | 当前持久化方式 |
|---|---|
| 过程日志／训练指标 | JSONL → Agent → Resource → 对应服务；指标可能降采样 |
| 评测最终指标 | `result.metrics` → 评测结果入库 |
| 训练最佳权重 | Agent 在容器退出后扫描输出目录，上传选中的一个权重文件 |
| 预测 CSV、图表、完整日志、其他 checkpoint | 当前没有通用的自动上传契约；仅写入 `/output` 不保证任务结束后仍可获取 |

Agent 会按文件名、后缀和路径长度选择最佳权重，优先名称包含 `best` 的文件，并不直接按 `result.weights` 指定路径上传。将唯一的最佳交付权重放在输出根目录，避免复制多个同名历史权重。上报的 `weights` 应指向这个文件。

训练上传对象为 `training/{taskId}/output/best.pt`（实际对象 key 带租户前缀）。这个存储名称不代表转换了模型格式；原文件是 `.pth` 等格式时，字节内容仍保持原样。

容器完成上报早于权重上传，页面出现 completed 或下载按钮也不足以证明上传成功。验收必须实际下载并加载权重。需要保留其他文件时，应单独扩展平台产物上传能力，不能在本指南中假定该功能已存在。

## 5. 如何复用原模型代码

### 5.1 优先使用可调用函数和回调

推荐在原模块中提供或薄封装以下接口；这不是平台已有的 SDK，也不要求所有模型统一文件名：

```python
def train(*, dataset_dir, output_dir, hyperparams, on_metric):
    """调用原训练流程；返回 {"metrics": {...}, "weights": "绝对路径"}。"""
    ...


def evaluate(*, dataset_dir, output_dir, checkpoint, hyperparams, on_metric):
    """用本次输入和权重执行预测并计算指标；返回 {"metrics": {...}}。"""
    ...
```

上面的省略号只表示原模型已有实现，不是可运行的算法示例。接口封装可以直接写在原模块，也可以放在 `src/model_api.py`，核心是调用原算法而非复制它。

没有框架回调时，在原循环中现有指标计算完成后加入可选 `on_metric(step, total, metrics)` 调用；默认回调为 None，使原命令行用法继续可用。最终返回本次已计算的指标和实际产物路径。模型接口用异常报告失败，不自行发送终态或调用 `sys.exit()`；终态和退出码统一由入口管理。

若只能通过命令行调用，`run.py` 可以用 subprocess 传递配置及路径、流式转发 stdout、检查退出码并读取本次结果文件。不要只等待进程结束后才读取全部日志；如果原程序没有可用的过程指标出口，仍需添加最小回调或结构化事件输出。

### 5.2 评测必须包含本次预测

本批图像模型的 `evaluate.py` 主要读取预测 CSV 计算指标。因此平台的 eval 流程应是：

```text
校验数据与 checkpoint
  → 原 predict 逻辑生成本次 predictions.csv
  → 原 evaluate 逻辑计算本次指标
  → 写出详细结果，并由 run.py 回传精简指标
```

不能直接读取镜像中历史 `outputs/metrics/metrics.json` 或 `test_predictions.csv` 作为本次评测结果。数据包和镜像中也不应带入这些历史产物作为运行默认输入。

## 6. `run.py` 参考骨架

下面的入口使用第 5 节的 `src.model_api` 接口。适配者需要实现该薄封装，或将 import 改为自己的模块；入口本身不提供算法或演示分数。`src/` 中建议保留 `__init__.py`，并使用包内相对导入。

该示例只展示平台边界。数据布局解析、原配置加载、超参数白名单、训练初始化方式以及输出路径重定向由模型接口实现。缺少这些实现时，入口应明确失败。

```python
# run.py
import json
import math
import os
from pathlib import Path
import sys
import traceback


def emit(event):
    line = json.dumps(event, ensure_ascii=False, allow_nan=False,
                      separators=(",", ":"))
    if len(line) > 1800:
        raise ValueError("JSONL 事件过长，请精简指标或消息")
    print(line, flush=True)


def scalar_metrics(values):
    if not isinstance(values, dict) or not values:
        raise ValueError("metrics 必须是非空对象")
    for key, value in values.items():
        if (not isinstance(key, str) or not key
                or type(value) not in (int, float)
                or not math.isfinite(value)):
            raise ValueError("指标必须使用非空名称和有限的 Python 数值")
    return values


def on_metric(step, total, metrics):
    if (type(step) is not int or type(total) is not int
            or total < 1 or not 1 <= step <= total):
        raise ValueError("step/total 必须满足 1 <= step <= total")
    emit({"type": "metric", "step": step, "total": total,
          "progress": min(99, 1 + int(98 * step / total)),
          "metrics": scalar_metrics(metrics)})


def require_checkpoint(value):
    if not isinstance(value, (str, Path)):
        raise ValueError("checkpoint 必须是文件路径")
    path = Path(value)
    if not path.is_absolute():
        raise ValueError("checkpoint 必须使用容器内绝对路径")
    path = path.resolve()
    if not path.is_file() or path.stat().st_size == 0:
        raise FileNotFoundError(f"权重不存在或为空: {path}")
    return path


def reject_constant(value):
    raise ValueError(f"JSON 中不允许 {value}")


def main():
    try:
        emit({"type": "status", "status": "running", "progress": 1})
        task = os.environ.get("AISYS_TASK", "train").strip().lower()
        if task not in ("train", "eval"):
            raise ValueError(f"不支持的任务: {task}")
        hp = json.loads(os.environ.get("AISYS_HYPERPARAMS") or "{}",
                        parse_constant=reject_constant)
        if not isinstance(hp, dict):
            raise ValueError("AISYS_HYPERPARAMS 必须是 JSON 对象")
        data = Path(os.environ.get("AISYS_DATASET_DIR", "/data/dataset")).resolve()
        out = Path(os.environ.get("AISYS_OUTPUT_DIR", "/output")).resolve()
        if not data.is_dir() or not any(data.iterdir()):
            raise ValueError(f"数据目录不存在或为空: {data}")
        if out.is_relative_to(data) or data.is_relative_to(out):
            raise ValueError("数据目录与输出目录不能相互包含")
        out.mkdir(parents=True, exist_ok=True)

        # 在异常处理范围内导入，依赖缺失也会产生明确失败。
        from src import model_api

        kwargs = dict(dataset_dir=data, output_dir=out,
                      hyperparams=hp, on_metric=on_metric)
        if task == "train":
            result = model_api.train(**kwargs)
        else:
            default = Path(__file__).resolve().parent / "weights" / "best.pt"
            checkpoint = require_checkpoint(hp.pop("checkpoint", str(default)))
            result = model_api.evaluate(checkpoint=checkpoint, **kwargs)
        if not isinstance(result, dict):
            raise ValueError("模型接口必须返回结果对象")

        payload = {"metrics": scalar_metrics(result.get("metrics"))}
        if task == "train":
            weight = require_checkpoint(result.get("weights"))
            if not weight.is_relative_to(out):
                raise ValueError("训练权重必须保存在输出目录中")
            payload["weights"] = str(weight)
        else:
            payload["weights"] = str(checkpoint)

        # 这是本地摘要；平台持久化分数依赖后面的 result 事件。
        (out / "result.json").write_text(
            json.dumps(payload, ensure_ascii=False, allow_nan=False, indent=2),
            encoding="utf-8")
        emit({"type": "result", "status": "completed",
              "progress": 100, "result": payload})
        return 0
    except Exception as exc:
        traceback.print_exc(file=sys.stderr)
        error = (type(exc).__name__ + ": " + str(exc))[:250]
        emit({"type": "result", "status": "failed",
              "progress": 100, "error": error})
        return 1


if __name__ == "__main__":
    sys.exit(main())
```

`checkpoint` 是这个示例为本地评测约定的超参数，表示容器内已存在的路径，不代表平台会下载它。使用 `best.pth` 的模型应调整默认文件名。数值、样本数、权重结构与类别是否正确，仍须在模型接口内校验。

## 7. 构建镜像和导出 tar

建议每个模型保留独立构建目录：

```text
<model>/
├── run.py
├── Dockerfile
├── .dockerignore
├── requirements.lock
├── src/
├── configs/
└── weights/
```

下面是构建结构示例。先按原模型验证并锁定依赖，准备源码、配置和真实权重，再构建；示例不替模型选择框架版本。

```dockerfile
FROM python:3.11-slim

ENV PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1 \
    AISYS_TASK=train \
    AISYS_DATASET_DIR=/data/dataset \
    AISYS_OUTPUT_DIR=/output

WORKDIR /opt/aisys
COPY requirements.lock ./requirements.lock
# 需要系统库的模型在这里添加相应 apt 安装步骤。
RUN python -m pip install --no-cache-dir -r requirements.lock

COPY run.py ./run.py
COPY src/ ./src/
COPY configs/ ./configs/
COPY weights/ ./weights/
RUN mkdir -p /data/dataset /output

WORKDIR /output
ENTRYPOINT ["python", "-u", "/opt/aisys/run.py"]
```

构建时固定经验证的 Python、框架及依赖版本，正式发布记录基础镜像 digest。CPU 包与 GPU 包分别验证；需要 torchvision 算子的模型应使用经验证兼容的 torch/torchvision 组合，而不是按数字相同理解版本兼容。申请 GPU 资源也不会自动把 CPU 版框架变成 GPU 版。

已训练权重、必要初始权重及运行必需的其他资产应随镜像提供。通过断网运行验证，避免首次训练／评测临时下载权重或字体。数据集和历史 outputs/history 不打入模型镜像。

推荐 `.dockerignore`：

```text
.git/
**/__pycache__/
**/*.pyc
data/
datasets/
outputs/
history/
checkpoints/
tests/
test_output/
*.tar
*.tar.gz
*.zip
```

先将需要的 checkpoint 放入 `weights/`，再使用上面的排除规则。不要照搬旧 YOLO 构建目录中排除 `src/`、`configs/` 的规则；新适配器需要它们。

在模型构建目录执行以下示例，按实际模型更换名称和版本：

```bash
docker build -t aisys/example-model:v1.0.0 .
docker save -o example-model-v1.0.0.tar aisys/example-model:v1.0.0
sha256sum example-model-v1.0.0.tar > example-model-v1.0.0.tar.sha256
docker load -i example-model-v1.0.0.tar
```

一个交付 tar 只包含本次模型版本的目标镜像。部署节点的架构必须与镜像一致；当前已验证的 `yolo:v3` 包是 Linux amd64。每次修改入口、依赖、配置或权重后使用新标签：Agent 检测到同名镜像已存在时会跳过下载和加载，覆盖旧标签可能继续运行旧内容。

### 7.1 从已上传版本导出 ONNX

在「模型列表 → 导出 ONNX」中选择就绪版本，或进入「模型详情 → 模型文件管理」操作。首次导出会在后台运行，关闭窗口后可重新打开查看结果。导出成功后点击「下载 ONNX」。重新导出失败时，之前的文件仍可下载。导出不会修改原镜像、版本和训练结果。

沿用上面 Dockerfile 的 `COPY weights/ ./weights/`。每次打包在该目录放入与评测入口一致的交付文件，勿混入其他版本的模型。转换服务从最新层往前读取，支持跨层保留的权重。它不会执行上传镜像中的代码，也不会在 `initial_weights/`、`checkpoints/` 或历史训练目录中猜选权重。

| 镜像内交付文件 | 导出要求 |
|---|---|
| `/opt/aisys/weights/best.pt` | 本项目的 Ultralytics YOLO 检查点，或包含 `state_dict` 和 `config.model` 的 TCN、LSTM、Informer 检查点 |
| `/opt/aisys/weights/best.pth` | 本项目的 ViT-B/16 或 Faster R-CNN ResNet50 FPN 权重，支持 `model_state` |
| `/opt/aisys/weights/model.onnx` | 自定义结构可以随包提供已导出的单文件图。与权重在同一层时优先使用该图，请在更换权重时同步更新 |

也可以直接上传上述检查点或单文件 ONNX 用于导出。原训练和评测通道依然要求 Docker 镜像包。仅有参数、缺少已适配结构的任意权重不能自动恢复计算图。直接提供的 ONNX 需通过结构检查和 ONNX Runtime 加载。PyTorch 导出还会用相同输入对比源模型与 ONNX 的输出。

当前导出为 FP32、opset 17、固定批量 1。YOLO 分类输入尺寸取自训练参数，已验证样例为 `[1,3,192,192]`。ViT 为 `[1,3,224,224]`，Faster R-CNN 为 `[1,3,128,128]`，三种车控时序模型为 `[1,2048,1]`。使用方应沿用训练时的预处理和标签映射。转换检查只验证推理一致性，正式评测仍需完整测试集。

从 `aisys/` 部署此次变更，已有平台基础服务需处于运行状态。

```bash
docker compose -f deploy/docker-compose.yml up -d --build --no-deps onnx-exporter model web
docker compose -f deploy/docker-compose.yml logs --tail=100 onnx-exporter model
```

转换服务仅在内部网络监听，不需要 Docker socket 或对象存储凭据。模型服务按租户、模型、版本和版本更新时间隔离存储，并在下载时签发 10 分钟有效的链接。部署时需为转换服务预留完整镜像包、提取权重和输出图的临时磁盘空间。当前单个包最大 32 GiB，单个交付文件最大 1 GiB，转换子进程超时为 15 分钟。

## 8. 本地验证：先证明模型真的运行，再上传平台

准备一个包含真实样本的小数据集，覆盖模型需要的类别与分区。使用与正式平台上传一致的归档结构解压后测试。下例假设：

- 当前目录是模型构建目录。
- `test_data/` 已放好第 2 节所述的完整数据布局；运行输出使用独立目录。
- 模型支持示例中的 epochs、batch_size 参数；不同模型按其参数表调整。

```bash
mkdir -p test_output/eval test_output/train

docker run --rm --network none \
  --mount "type=bind,src=$(pwd)/test_data,dst=/data/dataset,readonly" \
  --mount "type=bind,src=$(pwd)/test_output/eval,dst=/output" \
  -e AISYS_TASK=eval \
  aisys/example-model:v1.0.0 \
  > test_output/eval.stdout.jsonl 2> test_output/eval.stderr.log

docker run --rm --network none \
  --mount "type=bind,src=$(pwd)/test_data,dst=/data/dataset,readonly" \
  --mount "type=bind,src=$(pwd)/test_output/train,dst=/output" \
  -e AISYS_TASK=train \
  -e 'AISYS_HYPERPARAMS={"epochs":1,"batch_size":2}' \
  aisys/example-model:v1.0.0 \
  > test_output/train.stdout.jsonl 2> test_output/train.stderr.log
```

每条命令检查退出码及 stdout/stderr。不要仅凭输出目录里有旧文件判断成功；重复运行时使用新的输出目录。

| 验证项 | 通过条件 |
|---|---|
| 包装接口 | 依赖可导入，训练／评测调用的是原模型实现，原命令行入口仍可使用 |
| 直接评测 | 新输出目录中没有训练产物时，也能使用镜像内的已训练权重运行 |
| 真实训练 | 用少量真实样本训练至少一个 epoch，产生真实指标和可重新加载的权重 |
| 结果一致性 | 同一数据、权重、分区和参数下，对照原脚本的逐样本预测、类别顺序和指标；差异有解释 |
| 路径可配置 | 将挂载点换成 `/contract-data`、`/contract-output` 并设置对应环境变量后仍可运行；输入按只读挂载 |
| 数据错误 | 空数据、错误分区、未知类别、损坏文件及错误窗口长度明确失败，不启用自动合成数据 |
| 权重和参数错误 | 缺失／损坏权重、结构不匹配、非法 JSON、未知任务和不合法参数值明确失败 |
| 输出协议 | 正常完成恰好一个 completed 终态；可捕获失败恰好一个 failed 终态且非零退出，stderr 有原因；JSONL 无 NaN，单行不超 2000 字符 |
| 离线运行 | `--network none` 下可完成对应测试，运行时不下载必需资产 |

训练是否数值一致需考虑硬件及随机性；首先比较固定权重的评测输出，不能用“训练后准确率落在某区间”代替接口一致性验证。历史指标只作参考，不能作为新适配器的固定输出。

本地运行不经过 Agent 的解压和分区选择。若归档顶层直接是 train/val/test，还要按第 2 节模拟实际选中的挂载目录；只测完整目录不能证明平台路径正确。

## 9. 平台人工上传与验收

1. 在模型管理中新建模型。任务类型按实际任务选择：`image_classification`、`time_series` 或 `object_detection`。本批 RCNN 用于全图分类，应选择 `image_classification`。
2. 创建模型版本，config 至少包含与 tar 内标签一致的 `imageName`：

   ```json
   {"imageName":"aisys/example-model:v1.0.0"}
   ```

3. 上传 `docker save` 生成的 tar，等待模型版本 ready。源代码 tar、单独的 `.pt/.pth` 文件都不能直接代替镜像包；后端存储对象即使叫 `model.bin`，内容仍应是镜像 tar。
4. 上传并选择真实数据集版本，检查预览、类别、样本数、归档结构和模型要求。平台元数据展示正常不等于容器一定使用了正确分区。
5. 先发起评测：检查日志中实际权重、数据根目录和分区；检查最终指标与本地同条件结果一致。当前评测不能假定会透传任意自定义超参数，应先验证镜像默认评测配置。
6. 再发起短训练：检查实时日志、曲线和终态；完成后实际下载最佳权重，并按原模型格式加载验证。必要时封入新镜像版本再评测。
7. 记录镜像名、tar SHA256、源码与权重版本、数据版本、分区、参数以及验证结果。与已验证的 YOLO 共存测试，确认旧流程继续可用。

遇到任务完成但指标为空，先查 result 是否存在、是否超长以及是否包含 `result.metrics`；遇到权重下载 404，检查 Agent 上传日志，不能只检查容器完成状态。

## 10. 交付检查清单

- [ ] 变更范围限于平台入口、必要的路径／参数接口、指标回调和打包配置；算法改动单独说明。
- [ ] 原模型代码、配置、依赖与必要权重均已打入镜像，运行不依赖原机器目录。
- [ ] 数据布局、分区选择、类别映射及预处理要求已写入该模型的交付说明。
- [ ] 评测生成本次预测和指标，未读取历史结果冒充新结果。
- [ ] 支持 train/eval，使用可配置输入输出目录，输出与输入分离。
- [ ] JSONL 回传真实过程指标和最终 `result.metrics`，错误处理、行长和退出码满足第 4 节。
- [ ] 训练最佳权重唯一可识别，平台实际下载并加载通过。
- [ ] 详细产物的持久化范围写清楚，没有承诺当前平台尚未支持的自动上传。
- [ ] 使用新镜像标签，标签与版本 config 一致；交付 tar、SHA256、构建文件、参数说明和验证记录。

## 11. 代码依据与参考实现

核对平台行为时以这些代码为准；修改协议相关代码后同步更新本文：

| 文件 | 关注位置 |
|---|---|
| [Agent executor.go](../aisys-agent/executor.go) | `runModelContainer`、`resolveDatasetMountDir`、`runDockerAndStream`、`handleJsonlLine`、`cleanLogLine`、`findBestWeight` |
| [训练任务服务](../aisys-training/src/main/java/com/aisys/training/service/impl/TrainingTaskServiceImpl.java) | `publishTaskCommand` 的环境变量、`handleMetricsEvent` 的降采样 |
| [评测任务服务](../aisys-evaluation/src/main/java/com/aisys/evaluation/service/impl/EvaluationTaskServiceImpl.java) | `fillContainerSpec` 的镜像与数据来源、结果聚合 |
| [Resource 结果转发](../aisys-resource/src/main/java/com/aisys/resource/mq/ForwardServiceImpl.java) | `enrichEvalStatus`、`enrichTrainingStatus` 的结果字段解析 |
| [Resource 调度](../aisys-resource/src/main/java/com/aisys/resource/service/scheduler/SchedulingServiceImpl.java) | 环境变量透传、训练权重上传地址 |
| [时序预览服务](../aisys-dataset/src/main/java/com/aisys/dataset/service/TimeSeriesPreviewService.java) | zip 样本发现、类别／分区识别及 CSV/TSV 读取 |
| [训练权重下载说明](training-weights-download.md) | 上传、入库和下载流程；具体实现以当前代码为准 |
| [YOLO 入口](../model/yoloV3/run.py) / [RCNN 入口](../model/rcnn/run.py) | 已有模型接入示例，不应无条件复制其数据兜底或算法分支 |

`/data/huiyan/yolo：v3.tar` 是本批适配的已验证基准，内部标签为 `yolo:v3`。仓库 YOLO 入口与 tar 内实际入口存在差异，复现基准时需记录并核对镜像内容；不能把仓库当前文件自动视为已验证镜像的对应源码。


## 9. 五个改进模型的交付与导入

本轮模型为 RCNN、ViT、LSTM、TCN、Informer。每个模型目录独立包含协议边界、训练入口、算法源码、配置、权重、Dockerfile 和 build.sh；不引用父目录代码、不依赖其他模型或本地自定义基础镜像。各模型保留各自的网络、优化器、预处理和标签定义。缺失数据、缺失权重、非有限指标、显式请求无法使用的 CUDA 都会失败；不生成合成样本替代正式输入。

| 模型 | 输入 | 默认批大小 | 输入图像尺寸 | 已验证设备 |
|---|---|---:|---:|---|
| RCNN | train/val/test 下按原类别分 PNG/JPEG 等图片 | 4 | 128 | CPU、单 GPU |
| ViT | train/val/test 下按原类别分 PNG 图片 | 16 | 固定 224 | CPU、单 GPU |
| LSTM | train/val/test 下 normal/fault，每 CSV 一个 2048 点 value 窗口 | 128 | 不适用 | CPU、单 GPU |
| TCN | 同上 | 128 | 不适用 | CPU、单 GPU |
| Informer | 同上 | 128 | 不适用 | CPU、单 GPU |

- 版本配置使用各目录的 `version-config.json`。其中 `datasetMount`、`evalSplit`、`zipFilenameEncoding` 控制数据输入；`defaultBatchSize`、`defaultImageSize`、`defaultMemoryMB` 提供创建页默认值；`maxGpuCount=1` 同时限制创建页和训练调度。不要只复制 imageName 丢掉完整目录配置。
- 五个模型各自在自己的 Dockerfile 中安装经验证的 PyTorch 2.5.1 / torchvision 0.20.1 / CUDA 12.4 组合，匹配关系来自 [PyTorch 官方说明](https://docs.pytorch.org/get-started/previous-versions/)。CUDA 版镜像也可在不给 GPU 的容器中使用 CPU。单 GPU 支持不代表零 CPU；CPU 负责加载、预处理和调度运算。节点存在其他 GPU 进程时，需根据剩余显存调整批大小；平台当前按 GPU 数量分配，不预留显存。
- `scripts/package-five-models.sh [输出目录]` 默认输出到 `model/packages/`，分别生成 `rcnn-v1.tar`、`vit-v1.tar`、`lstm-v1.tar`、`tcn-v1.tar`、`informer-v1.tar`，每个 tar 只包含一个模型镜像，均可单独 `docker load -i <模型>-v1.tar`。各镜像内含自己的 `version-config.json`，目录外的配置副本用于创建平台版本时填写。
- 每个模型目录也可执行 `./build.sh [版本号] [导出目录]` 单独构建和导出压缩包。导入平台时使用对应模型的完整配置，不要只复制 imageName。
- Agent 支持原生 nvidia-smi 探测；当前 Docker Agent 使用已在宿主安装的 `GPU_PROBE_IMAGE` 运行一个断网短容器查询真实 GPU。Compose 对应 `AISYS_GPU_PROBE_IMAGE`；留空保持 CPU 节点可部署，不自动拉取探测镜像。该配置不能伪造 GPU 容量。

验证清单使用真实小样本、两轮训练，覆盖 CPU/GPU 训练、CPU/GPU 重新加载评测、原始打包权重、未分配 GPU 时的明确失败，以及只读容器根目录。完整数据集质量评测需在导入平台后另行执行；小样本数字不能用于模型排行。
