"""Install pinned upstream Android executables, checking the published release digests."""
import gzip
import hashlib
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
VERSION = "v1.19.34"
ASSETS = {
    "arm64-v8a": ("arm64-v8", "48a71fc6a68e2909587176e0ab7185d8f2fac298fa96ccdacf30ea86ab2359b5"),
    "armeabi-v7a": ("armv7", "a4959825f5af98f5a60c7b6ab0d23e766d647d17795315e3ac57b5b5bed918e7"),
    "x86": ("386", "60dcf0884d05dd4418a57d9cd1a8b859a45487aa259174376b49129ad4ea487a"),
    "x86_64": ("amd64", "99ce9a0226e12c718e749436d7ae0f35300b6e19f757edd09994efd1eab5d2ff"),
}

for abi, (arch, digest) in ASSETS.items():
    archive = ROOT / "build" / f"mihomo-{arch}.gz"
    archive.parent.mkdir(exist_ok=True)
    if not archive.exists() or hashlib.sha256(archive.read_bytes()).hexdigest() != digest:
        url = f"https://github.com/MetaCubeX/mihomo/releases/download/{VERSION}/mihomo-android-{arch}-{VERSION}.gz"
        subprocess.run(["curl", "-fsSL", "--retry", "3", url, "-o", str(archive)], check=True)
    if hashlib.sha256(archive.read_bytes()).hexdigest() != digest:
        raise ValueError(f"Unverified Mihomo binary for {abi}")
    target = ROOT / "app/src/main/jniLibs" / abi / "libmihomo.so"
    target.write_bytes(gzip.decompress(archive.read_bytes()))
    print(abi, target.stat().st_size)
