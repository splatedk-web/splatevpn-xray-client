"""Restore the four Android executables from the pinned upstream plugin APKs."""
from pathlib import Path
import hashlib
import json
import subprocess
import zipfile

root = Path(__file__).resolve().parents[1]
release = json.loads((root / "NATIVE_COMPONENTS.json").read_text(encoding="utf-8"))["naiveproxy"]
for abi, asset in release["platforms"].items():
    apk = root / "build" / f"naive-{abi}.apk"
    apk.parent.mkdir(exist_ok=True)
    def verified():
        return apk.exists() and "sha256:" + hashlib.sha256(apk.read_bytes()).hexdigest() == asset["releaseAssetDigest"]
    if not verified():
        subprocess.run(["curl", "-fsSL", "--retry", "3", asset["archive"], "-o", str(apk)], check=True)
    if not verified():
        raise ValueError(f"Invalid APK for {abi}")
    with zipfile.ZipFile(apk) as archive:
        binary = archive.read(f"lib/{abi}/libnaive.so")
    if hashlib.sha256(binary).hexdigest() != asset["sha256"]:
        raise ValueError(f"Unexpected NaiveProxy executable for {abi}")
    (root / asset["path"]).write_bytes(binary)
    print(abi, len(binary))
