"""Prepare an explicit Xray 26.9.30 A/B build without changing shipped binaries."""
from pathlib import Path
import hashlib
import json
import shutil
import subprocess

ROOT = Path(__file__).resolve().parents[1]
REVISION = "1f015a1d6f242e087370becbe60ff6a62f67c02e"
DESTINATION = ROOT / "app/build/native-compat"
manifest = {"version": "26.9.30", "gitRevision": REVISION, "sha256": {}}

for abi in ("arm64-v8a", "armeabi-v7a", "x86_64"):
    target = DESTINATION / abi
    target.mkdir(parents=True, exist_ok=True)
    for library in (ROOT / "app/src/main/jniLibs" / abi).glob("*.so"):
        if library.name != "libxray.so":
            shutil.copy2(library, target / library.name)
    binary = subprocess.check_output(
        ["git", "show", f"{REVISION}:app/src/main/jniLibs/{abi}/libxray.so"], cwd=ROOT
    )
    (target / "libxray.so").write_bytes(binary)
    manifest["sha256"][abi] = hashlib.sha256(binary).hexdigest()

(DESTINATION / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
print(DESTINATION)
