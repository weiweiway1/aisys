#!/usr/bin/env bash
# Run on the host with Docker access. Tests/builds only; never restarts services or writes business data.
set -euo pipefail
umask 022

repo=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
out=${1:-$(mktemp -d /tmp/aisys-yolo-fix1-verify-XXXXXX)}
dataset=${AISYS_VERIFY_DATASET:-/home/lab/huiYan/图像/engine_vision_system/data/发动机声纹图像数据集}
mkdir -p "$out"
chmod 755 "$out"
out=$(cd -- "$out" && pwd)
exec > >(tee "$out/verify.log") 2>&1
printf 'Verification output: %s\n' "$out"
docker info >/dev/null
test -d "$dataset/test"
cd -- "$repo"

# Isolated build workspace: Go formatting and Maven targets never modify the source tree.
mkdir -p "$out/go" "$out/source" "$out/context" "$out/smoke-output" "$out/full-output"
modules=()
for pom in aisys-*/pom.xml; do modules+=("${pom%/pom.xml}"); done
tar --exclude=target -cf - pom.xml deploy/maven-settings.xml "${modules[@]}" | tar -xf - -C "$out/source"
docker run --rm -v "$repo/aisys-agent:/source:ro" -v "$out/go:/work" -w /work \
  -e GOPROXY=https://goproxy.cn,direct golang:1.24 \
  sh -eu -c 'cp /source/*.go /source/go.mod /source/go.sum .; gofmt -w *.go; go test -race -count=1 ./...; CGO_ENABLED=0 go build -o agent .'
docker run --rm -v "$out/source:/work" -w /work maven:3.9-eclipse-temurin-25 \
  mvn -s deploy/maven-settings.xml -pl aisys-evaluation,aisys-resource -am -B test

# Ensure the base is the image whose runtime and weights were inspected in the handover.
base_id=sha256:1fbac2c59ec3f278a975b7d01ee0c1d8f09dd221dceff95c9fd98f077a2904a2
if ! docker image inspect yolo:v1 >/dev/null 2>&1; then
  printf '%s  %s\n' 18bf3d21b8801c6808b9ff8ef524118746fd3a03a5584adc9aad6f5c7fd6f49b "$repo/model/yoloV3/exports/yolo-v1-original.tar" | sha256sum -c -
  docker load -i "$repo/model/yoloV3/exports/yolo-v1-original.tar"
fi
test "$(docker image inspect -f '{{.Id}}' yolo:v1)" = "$base_id"
cp model/yoloV3/run.py model/yoloV3/Dockerfile.fix1 "$out/context/"
adapter_sha=$(sha256sum "$out/context/run.py" | cut -d ' ' -f 1)
if docker image inspect yolo:v1-fix1 >/dev/null 2>&1; then
  # Reuse only an identical build produced by this script; never overwrite a cached tag.
  test "$(docker image inspect -f '{{index .Config.Labels "aisys.adapter.sha256"}}' yolo:v1-fix1)" = "$adapter_sha"
  test "$(docker image inspect -f '{{index .Config.Labels "aisys.base.image"}}' yolo:v1-fix1)" = "$base_id"
else
  docker build --pull=false --label "aisys.adapter.sha256=$adapter_sha" --label "aisys.base.image=$base_id" \
    -f "$out/context/Dockerfile.fix1" -t yolo:v1-fix1 "$out/context"
fi
docker run --rm --network none --entrypoint python3 -w /opt/aisys \
  -v "$repo/model/yoloV3/test_run.py:/opt/aisys/test_run.py:ro" \
  -e YOLO_CONFIG_DIR=/tmp/ultralytics yolo:v1-fix1 -m unittest -v test_run
docker run --rm --network none --entrypoint python3 yolo:v1-fix1 -c \
  'import hashlib,importlib.metadata,json; from pathlib import Path; p=Path("/opt/aisys/weights/best.pt"); h=hashlib.sha256(p.read_bytes()).hexdigest(); assert h=="3d92b434c0126644ee5599b5296df2e6d350512aaeb13be3521b09e9d37f7cad"; print(json.dumps({"weightSha256":h,"versions":{x:importlib.metadata.version(x) for x in ("ultralytics","torch","torchvision")}}))' \
  | tee "$out/runtime.json"

python3 - "$dataset" "$out" <<'PY'
from pathlib import Path
import hashlib, json, shutil, sys
source, out = map(Path, sys.argv[1:])
classes = sorted(p.name for p in (source / "test").iterdir() if p.is_dir())
assert len(classes) == 8, classes
manifest = []
for split in ("train", "val", "test"):
    for name in classes:
        images = sorted((source / split / name).glob("*.png"))
        assert images, (split, name)
        for p in images[:2]:
            target = out / "smoke-data" / split / name / p.name
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(p, target)
        if split == "test":
            for p in images:
                manifest.append({"path": str(p.relative_to(source)), "sha256": hashlib.sha256(p.read_bytes()).hexdigest()})
assert len(manifest) == 3000, len(manifest)
(out / "test-manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
PY

for scope in smoke full; do
  input=$dataset
  if [ "$scope" = smoke ]; then input=$out/smoke-data; fi
  docker run --rm --network none \
    -v "$input:/data/dataset:ro" -v "$out/$scope-output:/output" \
    -e AISYS_TASK=eval -e AISYS_DATASET_MOUNT=root -e AISYS_EVAL_SPLIT=test \
    -e YOLO_CONFIG_DIR=/tmp/ultralytics -e TQDM_DISABLE=1 \
    yolo:v1-fix1 | tee "$out/$scope.jsonl"
done
python3 - "$out" <<'PY'
import json, math, sys
from pathlib import Path
out = Path(sys.argv[1])
for scope, count in (("smoke", 16), ("full", 3000)):
    results = []
    for line in (out / f"{scope}.jsonl").read_text().splitlines():
        try: frame = json.loads(line)
        except ValueError: continue
        if frame.get("type") == "result": results.append(frame)
    assert len(results) == 1 and results[0]["status"] == "completed", results
    result = results[0]["result"]
    assert result["sampleCount"] == count and result["classCount"] == 8 and result["split"] == "test", result
    metrics = result["metrics"]
    assert all(math.isfinite(metrics[key]) for key in ("top1_acc", "top5_acc")), result
    assert 0 <= metrics["top1_acc"] <= metrics["top5_acc"] <= 1, result
    assert (out / f"{scope}-output/eval/eval_run/metrics.json").is_file()
    print(scope, json.dumps(result, ensure_ascii=False))
PY

# Record existing service image IDs for rollback; build replacements without restarting anything.
docker compose -f deploy/docker-compose.yml images --format json > "$out/service-images-before.json"
docker compose -f deploy/docker-compose.yml build agent evaluation resource web
docker image inspect -f '{{.Id}}' yolo:v1-fix1 > "$out/model-image-id.txt"
docker save -o "$out/yolo-v1-fix1.tar" yolo:v1-fix1
# docker save may create mode 0600 even with umask 022; the normal user must read/upload the archive.
chmod 644 "$out/yolo-v1-fix1.tar"
sha256sum "$out/yolo-v1-fix1.tar" > "$out/model-archive.sha256"
git rev-parse HEAD > "$out/source-head.txt"
sha256sum aisys-agent/*.go model/yoloV3/run.py model/yoloV3/Dockerfile.fix1 \
  aisys-evaluation/src/main/java/com/aisys/evaluation/service/impl/EvaluationContainerConfig.java \
  aisys-evaluation/src/main/java/com/aisys/evaluation/service/impl/EvaluationTaskServiceImpl.java \
  aisys-evaluation/src/main/java/com/aisys/evaluation/mq/EvaluationCommandMessage.java \
  aisys-resource/src/main/java/com/aisys/resource/mq/{EvaluationResultPayload,ForwardServiceImpl}.java \
  aisys-web/src/views/evaluation/tasks/index.vue > "$out/changed-source.sha256"
printf 'All checks passed. Artifacts: %s\nServices have not been restarted; the model has not been uploaded.\n' "$out"
