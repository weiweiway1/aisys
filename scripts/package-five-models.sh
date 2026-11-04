#!/usr/bin/env bash
# Optional batch entry; every model directory also has its own independent build script.
set -euo pipefail
repo=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
out=${1:-$repo/model/packages}
mkdir -p "$out"
out=$(cd -- "$out" && pwd)
images=()
temporary=""
trap 'if [ -n "$temporary" ]; then rm -f -- "$temporary"; fi' EXIT
for name in rcnn vit lstm tcn informer; do
  image="$name:v1"
  docker build -t "$image" "$repo/model/$name"
  temporary=$(mktemp "$out/.$name-v1.tar.XXXXXX")
  docker save -o "$temporary" "$image"
  mv -- "$temporary" "$out/$name-v1.tar"
  temporary=""
  (cd -- "$out" && sha256sum "$name-v1.tar" > "$name-v1.tar.sha256")
  cp "$repo/model/$name/version-config.json" "$out/$name-version-config.json"
  chmod 644 "$out/$name-v1.tar" "$out/$name-v1.tar.sha256" "$out/$name-version-config.json"
  images+=("$image")
done
docker image inspect "${images[@]}" > "$out/image-manifest.json"
chmod 644 "$out/image-manifest.json"
