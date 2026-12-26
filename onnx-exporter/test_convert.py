"""Run with python -m unittest -v test_convert in the exporter environment."""
import io
import json
from pathlib import Path
import tarfile
import tempfile
import unittest

import torch

import tcn
from convert import InvalidModel, convert, get_source


def add_file(archive, name, data):
    info = tarfile.TarInfo(name)
    info.size = len(data)
    archive.addfile(info, io.BytesIO(data))


class ExportTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.source = self.root / "model.bin"
        self.target = self.root / "model.onnx"

    def package(self, *layers):
        names = [f"blobs/sha256/layer{i}" for i in range(len(layers))]
        with tarfile.open(self.source, "w") as outer:
            for name, files in zip(names, layers):
                raw = io.BytesIO()
                with tarfile.open(fileobj=raw, mode="w:gz") as layer:
                    for path, data in files.items():
                        add_file(layer, path, data)
                add_file(outer, name, raw.getvalue())
            add_file(outer, "manifest.json", json.dumps([{"Layers": names}]).encode())

    def test_standard_layer_and_patch(self):
        self.package({"opt/aisys/weights/best.pt": b"original"},
                     {"./opt/aisys/weights/best.pt": b"current",
                      "opt/aisys/initial_weights/best.pt": b"wrong"},
                     {"opt/aisys/run.py": b"raise RuntimeError()"})
        path, converted = get_source(self.source, self.root)
        self.assertFalse(converted)
        self.assertEqual(path.read_bytes(), b"current")

    def test_missing_weights_never_uses_training_files(self):
        self.package({"opt/aisys/checkpoints/best.pt": b"wrong",
                      "opt/aisys/initial_weights/best.pt": b"wrong",
                      "../opt/aisys/weights/best.pt": b"wrong"})
        with self.assertRaisesRegex(InvalidModel, "/opt/aisys/weights/"):
            convert(self.source, self.target)
        self.assertFalse(self.target.exists())

    def test_deleted_weight_is_not_recovered_from_older_layers(self):
        self.package({"opt/aisys/weights/best.pt": b"old"},
                     {"opt/aisys/weights/.wh.best.pt": b""})
        with self.assertRaises(InvalidModel):
            get_source(self.source, self.root)

    def test_unsupported_checkpoint(self):
        torch.save({"state_dict": {}}, self.source)
        with self.assertRaisesRegex(InvalidModel, "网络结构"):
            convert(self.source, self.target)

    def test_tcn_and_preexported_graph(self):
        state = {"config": {"model": {}}, "state_dict": tcn.Model().state_dict()}
        torch.save(state, self.source)
        convert(self.source, self.target)
        graph = self.target.read_bytes()
        self.package({"opt/aisys/weights/model.onnx": graph})
        convert(self.source, self.root / "reused.onnx")
        self.assertEqual((self.root / "reused.onnx").read_bytes(), graph)


if __name__ == "__main__":
    unittest.main()
