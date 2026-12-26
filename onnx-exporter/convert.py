"""Convert an uploaded model version, never import source code from the upload."""
import json
from pathlib import Path
import shutil
import sys
import tarfile
import zipfile

import numpy as np
import onnx
import onnxruntime as ort
import torch
from torch import nn

import informer
import lstm
import tcn

# The public upload key ends in model.bin, including for older docker save archives.
# These are the runtime weights in the platform images, not the initial/pretraining weights.
WEIGHTS = [
    "opt/aisys/weights/model.onnx",
    "opt/aisys/weights/best.pt",
    "opt/aisys/weights/best.pth",
]
MAX_WEIGHT = 1024 ** 3


class InvalidModel(Exception):
    pass


def image_weights(archive, destination):
    """Walk docker save layers newest first. Copy only a single regular file."""
    try:
        manifest = archive.getmember("manifest.json")
        if not manifest.isfile() or manifest.size > 1024 ** 2:
            raise InvalidModel("Docker 镜像清单无效")
        images = json.load(archive.extractfile(manifest))
        if len(images) != 1:
            raise InvalidModel("每个模型版本请提供一个 Docker 镜像")
        layers = images[0]["Layers"]
        if not isinstance(layers, list) or len(layers) > 256:
            raise InvalidModel("Docker 镜像分层清单无效")
        hidden = set()
        for name in reversed(layers):
            layer = archive.getmember(name)
            if not layer.isfile():
                raise InvalidModel("镜像层必须为普通文件")
            best = len(WEIGHTS)
            with tarfile.open(fileobj=archive.extractfile(layer), mode="r|*") as files:
                for item in files:
                    path = item.name.removeprefix("./")
                    if "/.wh." in path or path.startswith(".wh."):
                        parent, _, marker = path.rpartition("/")
                        prefix = (parent + "/" if parent else "") + marker[4:]
                        if marker == ".wh..wh..opq":
                            prefix = parent
                        hidden.update(w for w in WEIGHTS if w == prefix or w.startswith(prefix + "/"))
                    if path not in WEIGHTS or path in hidden or WEIGHTS.index(path) >= best:
                        continue
                    if not item.isfile() or not 0 < item.size <= MAX_WEIGHT:
                        raise InvalidModel("镜像内权重必须是 1 GiB 以内的普通文件")
                    best = WEIGHTS.index(path)
                    with destination.open("wb") as output:
                        shutil.copyfileobj(files.extractfile(item), output, 1024 ** 2)
            if best < len(WEIGHTS):
                return destination, WEIGHTS[best].endswith(".onnx")
    except (KeyError, TypeError, ValueError, tarfile.TarError) as exc:
        raise InvalidModel("无法读取 Docker 镜像，请检查 docker save 归档") from exc
    raise InvalidModel("镜像中未找到权重，请按打包规范在 /opt/aisys/weights/ 放入 best.pt、best.pth 或 model.onnx")


def get_source(path, work):
    # torch.save archives are ZIP files. Do not treat a random pickle as executable code.
    # A tar can end with a small ZIP checkpoint, making is_zipfile(tar) true.
    if tarfile.is_tarfile(path):
        with tarfile.open(path) as archive:
            return image_weights(archive, work / "weights.bin")
    if path.stat().st_size > MAX_WEIGHT:
        raise InvalidModel("单个模型文件超过 1 GiB，或上传的镜像包格式无效")
    return path, not zipfile.is_zipfile(path)


def load_checkpoint(path):
    # Explicit allowlist for the project's Ultralytics checkpoints. Never use
    # weights_only=False, dynamically import names from a pickle or start the uploaded image.
    from torchvision import transforms as T
    from ultralytics.nn import modules as yolo
    from ultralytics.nn.tasks import ClassificationModel, DetectionModel

    allowed = [
        ClassificationModel, DetectionModel, yolo.Classify, yolo.Detect, yolo.Conv,
        yolo.C2f, yolo.Bottleneck, yolo.SPPF, yolo.Concat, yolo.DFL,
        nn.Conv2d, nn.BatchNorm2d, nn.SiLU, nn.Sequential, nn.ModuleList, nn.Dropout,
        nn.AdaptiveAvgPool2d, nn.Linear, nn.MaxPool2d, nn.Upsample, nn.Identity,
        T.Compose, T.Resize, T.ToTensor, T.Normalize, T.CenterCrop, T.InterpolationMode,
    ]
    try:
        with torch.serialization.safe_globals(allowed):
            obj = torch.load(path, map_location="cpu", weights_only=True)
    except Exception as exc:
        raise InvalidModel("无法安全加载此权重，请使用支持的 PyTorch 检查点，或在镜像内提供 model.onnx") from exc
    if not isinstance(obj, dict):
        raise InvalidModel("请提供包含模型参数的 PyTorch 检查点")
    net = obj.get("ema")
    if net is None:
        net = obj.get("model")
    if isinstance(net, (ClassificationModel, DetectionModel)):
        head = net.model[-1]
        head.export = True
        head.format = "onnx"
        size = int(obj.get("train_args", {}).get("imgsz", 224 if isinstance(head, yolo.Classify) else 640))
        if not 32 <= size <= 2048:
            raise InvalidModel("YOLO 输入尺寸应在 32 到 2048 之间")
        return net, (1, 3, size, size), ["probabilities" if isinstance(head, yolo.Classify) else "predictions"]

    state = obj.get("state_dict", obj.get("model_state", obj.get("model_state_dict", obj)))
    config = obj.get("config", {}).get("model")
    if "heads.1.weight" in state or "heads.head.weight" in state:
        from torchvision.models import vit_b_16
        if "heads.1.weight" in state:
            net = vit_b_16(weights=None)
            net.heads = nn.Sequential(nn.Dropout(), nn.Linear(768, state["heads.1.weight"].shape[0]))
        else:
            net = vit_b_16(weights=None, num_classes=state["heads.head.weight"].shape[0])
        shape, outputs = (1, 3, 224, 224), ["logits"]
    elif "roi_heads.box_predictor.cls_score.weight" in state:
        from torchvision.models.detection import fasterrcnn_resnet50_fpn
        net = fasterrcnn_resnet50_fpn(weights=None, weights_backbone=None,
                                      num_classes=state["roi_heads.box_predictor.cls_score.weight"].shape[0])
        net.load_state_dict(state, strict=True)
        return Detector(net), (1, 3, 128, 128), ["boxes", "labels", "scores"]
    else:
        factory = next((cls for key, cls in (
            ("net.0.net.0.weight", tcn.Model), ("rnn.weight_ih_l0", lstm.Model),
            ("distil.0.weight", informer.Model),
        ) if key in state), None)
        if factory is None or not isinstance(config, dict):
            raise InvalidModel("缺少可识别的网络结构或 config.model 配置，请提供完整检查点或随镜像提供 model.onnx")
        net = factory(**config)
        shape, outputs = (1, 2048, config.get("input_size", 1)), ["logits"]
    net.load_state_dict(state, strict=True)
    return net, shape, outputs


class Detector(nn.Module):
    def __init__(self, detector):
        super().__init__()
        self.detector = detector

    def forward(self, x):
        result = self.detector([x[0]])[0]
        return result["boxes"], result["labels"], result["scores"]


def check_onnx(path):
    # Single-file delivery only. Never resolve external data from an uploaded graph.
    graph = onnx.load(str(path), load_external_data=False)
    onnx.checker.check_model(graph, full_check=True)
    del graph
    opts = ort.SessionOptions()
    opts.intra_op_num_threads = 2
    return ort.InferenceSession(path.read_bytes(), opts, providers=["CPUExecutionProvider"])


def convert(source, target):
    path, already_onnx = get_source(source, target.parent)
    if already_onnx:
        try:
            check_onnx(path)
        except Exception as exc:
            raise InvalidModel("无法识别该模型，请上传支持的 .pt、.pth、Docker 镜像包或独立的 .onnx 文件") from exc
        shutil.copyfile(path, target)
        return

    torch.backends.mha.set_fastpath_enabled(False)
    torch.set_num_threads(2)
    torch.manual_seed(123)
    net, shape, outputs = load_checkpoint(path)
    net.float().eval()
    sample = torch.rand(shape)
    with torch.no_grad():
        reference = net(sample)
        torch.onnx.export(net, (sample,), str(target), input_names=["input"], output_names=outputs,
                          opset_version=17, dynamo=False, external_data=False)
    if isinstance(reference, torch.Tensor):
        reference = (reference,)
    results = check_onnx(target).run(outputs, {"input": sample.numpy()})
    for expected, actual in zip(reference, results, strict=True):
        if (expected.shape != actual.shape or not np.isfinite(actual).all()
                or not np.allclose(actual, expected.numpy(), rtol=1e-3, atol=1e-4)):
            raise InvalidModel("ONNX 与源模型的试运行结果不一致，已停止发布，请检查算子和权重")


if __name__ == "__main__":
    try:
        convert(Path(sys.argv[1]), Path(sys.argv[2]))
    except InvalidModel as exc:
        print(str(exc), file=sys.stderr)
        sys.exit(2)
