"""Verify built-in Anti-DPI entry points, engine and notices in an actual APK.

Usage: python scripts/verify_antidpi_release.py app.apk
Also run check_apk_16k.py and IgareckRuntimeTest against the release variant.
"""
import argparse
import json
import struct
from zipfile import ZipFile


def dex_symbols(data):
    def uint(offset):
        return struct.unpack_from("<I", data, offset)[0]

    string_count, string_offset = uint(56), uint(60)
    strings = []
    for index in range(string_count):
        offset = uint(string_offset + index * 4)
        while data[offset] & 0x80:
            offset += 1
        offset += 1
        strings.append(data[offset:data.index(b"\0", offset)].decode("utf-8", errors="replace"))
    types = [strings[uint(uint(68) + index * 4)] for index in range(uint(64))]
    classes = {types[uint(uint(100) + index * 32)] for index in range(uint(96))}
    methods = set()
    for index in range(uint(88)):
        class_id, _, name_id = struct.unpack_from("<HHI", data, uint(92) + index * 8)
        methods.add((types[class_id], strings[name_id]))
    return classes, methods


def verify(path):
    with ZipFile(path) as apk:
        names = set(apk.namelist())
        classes, methods = set(), set()
        for name in names:
            if name.startswith("classes") and name.endswith(".dex"):
                found_classes, found_methods = dex_symbols(apk.read(name))
                classes.update(found_classes)
                methods.update(found_methods)
        prefix = "Lcom/igareck/antidpi/"
        for name in ("SplateIgareckBridge", "PacketWorker", "NativePacketService", "ProxyService",
                     "AdbActivationService", "UsbActivationProvider", "WorkerBootstrapReceiver"):
            assert prefix + name + ";" in classes, f"Missing release entry point: {name}"
        for method in ("status", "profiles", "reattach", "activate", "start", "stop", "startBatch", "stopBatch"):
            assert (prefix + "SplateIgareckBridge;", method) in methods, f"Missing reflected method: {method}"
        assert (prefix + "PacketWorker;", "main") in methods, "Shell worker main was removed"
        abis = {name.split("/")[1] for name in names if name.startswith("lib/") and name.endswith(".so")}
        supported = abis & {"arm64-v8a", "armeabi-v7a", "x86_64"}
        assert supported, "APK has no supported Anti-DPI ABI"
        for abi in supported:
            for library in ("libnfqws2.so", "libconscrypt_jni.so", "libspake2.so"):
                assert f"lib/{abi}/{library}" in names, f"Missing {abi}/{library}"
        for asset in ("profiles.json", "BUILD_INFO.json", "THIRD_PARTY_NOTICES.txt",
                      "licenses/Igareck-Android-GPL-3.0-or-later.txt"):
            assert "assets/" + asset in names, f"Missing asset: {asset}"
        profiles = json.loads(apk.read("assets/profiles.json"))
        assert len(profiles["profiles"]) == 484, "Strategy catalogue is incomplete"
        print(f"PASS: Anti-DPI bridge, shell worker, native libraries ({', '.join(sorted(supported))}), catalogue and licenses: {path}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk")
    verify(parser.parse_args().apk)
