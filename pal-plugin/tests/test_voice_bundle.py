import hashlib
import importlib.util
import json
from pathlib import Path
import zipfile

import pytest


def test_builtin_bundle_is_reproducible_and_never_copies_voiceprint(tmp_path, monkeypatch):
    source = Path(__file__).resolve().parents[2] / "scripts/fetch_voice_models.py"
    spec = importlib.util.spec_from_file_location("voice_pack", source)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    monkeypatch.setattr(module, "ROOT", tmp_path)
    (tmp_path / "scripts").mkdir()
    content = b"public-model"
    (tmp_path / "scripts/voice_models.json").write_text(json.dumps({"files": {"speaker.onnx": {"sha256": hashlib.sha256(content).hexdigest(), "size": len(content)}}}))
    (tmp_path / "scripts/voice_keywords.txt").write_text("hey pal")
    local = tmp_path / "private.zip"
    with zipfile.ZipFile(local, "w") as archive:
        archive.writestr("speaker.onnx", content)
        archive.writestr("voiceprint.json", "private-owner-embedding")
    output = tmp_path / "bundle.zip"
    module.pack(output, local_pack=local)
    first = output.read_bytes()
    with zipfile.ZipFile(output) as archive:
        assert set(archive.namelist()) == {"speaker.onnx", "keywords.txt", "manifest.json"}
        assert b"private-owner-embedding" not in first
    module.pack(output, local_pack=local)
    assert output.read_bytes() == first
    with zipfile.ZipFile(local, "w") as archive:
        archive.writestr("speaker.onnx", b"corrupted")
    with pytest.raises(ValueError):
        module.pack(output, local_pack=local)
    assert output.read_bytes() == first
