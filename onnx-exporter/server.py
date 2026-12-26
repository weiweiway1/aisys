"""Internal streaming endpoint. No access to Docker, model code or storage credentials."""
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory

MAX_UPLOAD = 32 * 1024**3


class Handler(BaseHTTPRequestHandler):
    timeout = 120

    def fail(self, status, message):
        data = message.encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        if self.path != "/export":
            return self.send_error(404)
        try:
            remaining = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            remaining = 0
        if not 0 < remaining <= MAX_UPLOAD:
            return self.fail(413, "上传文件大小不在可处理范围内")
        with TemporaryDirectory() as directory:
            source = Path(directory) / "source"
            target = Path(directory) / "model.onnx"
            with source.open("wb") as out:
                while remaining:
                    chunk = self.rfile.read(min(remaining, 1024**2))
                    if not chunk:
                        return self.fail(400, "未收到完整模型")
                    out.write(chunk)
                    remaining -= len(chunk)
            try:
                run = subprocess.run(
                    [sys.executable, str(Path(__file__).with_name("convert.py")), source, target],
                    timeout=900, stderr=subprocess.PIPE, text=True, errors="replace",
                )
            except subprocess.TimeoutExpired:
                return self.fail(504, "导出超过 15 分钟，请检查模型大小和算子")
            if run.returncode == 2 and run.stderr.strip():
                return self.fail(422, run.stderr.strip().splitlines()[-1][:300])
            if run.returncode != 0 or not target.is_file():
                self.log_error("Conversion failed: %s", run.stderr[-2000:])
                return self.fail(422, "导出或推理校验失败，请检查模型结构、参数及算子兼容性")
            self.send_response(200)
            self.send_header("Content-Type", "application/octet-stream")
            self.send_header("Content-Length", str(target.stat().st_size))
            self.end_headers()
            with target.open("rb") as data:
                shutil.copyfileobj(data, self.wfile, 1024**2)


if __name__ == "__main__":
    HTTPServer(("0.0.0.0", 8090), Handler).serve_forever()
