"""Download and verify pinned VoxLock ONNX model artifacts for offline runtime."""
from __future__ import annotations

import hashlib
import json
import sys
import urllib.request
from pathlib import Path

VOXLOCK_REPO = "arbazsiddiqui/voxlock"
VOXLOCK_REVISION = "a50f4e1d109301d4b6f61dec57ebb1a61e7d8f03"
BASE_URL = f"https://huggingface.co/{VOXLOCK_REPO}/resolve/{VOXLOCK_REVISION}/onnx"

PINNED_FILES: dict[str, str] = {
    "enroll.onnx": "86645cba23f207def0b31a6e74a615d3b7a813b4fdf957c53b3af2905ba2ffd3",
    "chunk_int8.onnx": "f0d2b0aaf95affe8894ea008d0105be4f5f5354f7244835534c31b1a7dd4699a",
}


def sha256_file(path: Path) -> str:
    """Compute the lowercase hex SHA-256 digest of a file."""
    digest = hashlib.sha256()
    with path.open("rb") as src:
        for chunk in iter(lambda: src.read(65536), b""):
            digest.update(chunk)
    return digest.hexdigest()


def _download_verified(name: str, expected_sha: str, target_dir: Path) -> dict[str, object]:
    url = f"{BASE_URL}/{name}"
    dest = target_dir / name
    tmp = target_dir / f".{name}.tmp"
    try:
        urllib.request.urlretrieve(url, tmp)
        actual_sha = sha256_file(tmp)
        if actual_sha != expected_sha:
            raise RuntimeError(
                f"SHA-256 mismatch for {name}: expected {expected_sha}, got {actual_sha}"
            )
        tmp.replace(dest)
    except Exception:
        tmp.unlink(missing_ok=True)
        raise
    return {"sha256": actual_sha, "bytes": dest.stat().st_size, "url": url}


def fetch_models(target_dir: Path) -> Path:
    """Fetch pinned VoxLock ONNX artifacts, verify digests, and write provenance.json."""
    target_dir.mkdir(parents=True, exist_ok=True)
    artifacts = {
        name: _download_verified(name, expected_sha, target_dir)
        for name, expected_sha in PINNED_FILES.items()
    }
    provenance = {
        "repo": VOXLOCK_REPO,
        "revision": VOXLOCK_REVISION,
        "files": artifacts,
    }
    provenance_path = target_dir / "provenance.json"
    provenance_path.write_text(json.dumps(provenance, indent=2) + "\n", encoding="utf-8")
    return provenance_path


def main(argv: list[str]) -> int:
    target = Path(argv[1] if len(argv) > 1 else "/app/models/voxlock")
    fetch_models(target)
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
