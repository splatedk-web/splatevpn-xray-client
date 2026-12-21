"""Build and exercise subscription and tunnel resilience on a disposable emulator."""
from pathlib import Path
import argparse
import json
import os
import shutil
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[2]
CLASSES = [
    "com.danieldk.splatevpn.vpn.TunnelPayloadHealthTest",
    "com.danieldk.splatevpn.vpn.VpnStatusRecoveryTest",
    "com.danieldk.splatevpn.data.ServerRealDelayPayloadTest",
    "com.danieldk.splatevpn.data.SubscriptionAntiDpiRecoveryTest",
    "com.danieldk.splatevpn.data.SubscriptionRepositorySafetyTest",
    "com.danieldk.splatevpn.data.TorSubscriptionInitialLoadTest",
]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="Disposable emulator serial")
    parser.add_argument("--skip-build", action="store_true")
    parser.add_argument("--classes", default=",".join(CLASSES))
    parser.add_argument("--native-antidpi", action="store_true",
                        help="Activate and verify the packaged Anti-DPI on this emulator")
    parser.add_argument("--native-only", action="store_true",
                        help="With --skip-build, retain the installed app and run only native checks")
    parser.add_argument("--service-failover", action="store_true",
                        help="Also exercise the real VPN service failover journey")
    args = parser.parse_args()
    if args.native_only and not args.skip_build:
        parser.error("--native-only requires --skip-build and already installed matching artifacts")
    args.native_antidpi = args.native_antidpi or args.native_only
    if not args.serial.startswith("emulator-"):
        parser.error("Use a disposable emulator; physical devices are not accepted")
    adb = shutil.which("adb")
    if adb is None:
        parser.error("adb is not available on PATH")
    output = ROOT / "build" / "network-resilience-qa"
    output.mkdir(parents=True, exist_ok=True)

    def run(command, name, timeout=300):
        log = output / (name + ".log")
        with log.open("w", encoding="utf-8") as stream:
            result = subprocess.run(command, cwd=ROOT, stdout=stream,
                                    stderr=subprocess.STDOUT, timeout=timeout)
        captured = log.read_text(encoding="utf-8", errors="replace")
        if result.returncode:
            print("\n".join(captured.splitlines()[-25:]))
            raise RuntimeError(f"{name} failed; see {log}")
        return captured

    def device(*command, name, timeout=90):
        return run([adb, "-s", args.serial, *command], name, timeout)

    if device("shell", "getprop", "sys.boot_completed", name="boot").strip() != "1":
        raise RuntimeError("The emulator has not completed booting")
    if not args.skip_build:
        wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
        run([str(wrapper), ":app:testDebugUnitTest", "--tests",
             "com.danieldk.splatevpn.data.Subscription*Test", "--tests",
             "com.danieldk.splatevpn.data.Tor*Test", "--tests",
             "com.danieldk.splatevpn.vpn.Tunnel*Test", "--tests",
             "com.danieldk.splatevpn.data.ServerProbeBatchTest", ":app:assembleDebug",
             ":app:assembleDebugAndroidTest", "--console=plain"], "build", 900)
        print("PASS: focused unit tests and debug APK build")

    metadata_file = ROOT / "app/build/outputs/apk/debug/output-metadata.json"
    metadata = json.loads(metadata_file.read_text(encoding="utf-8"))
    abi = device("shell", "getprop", "ro.product.cpu.abi", name="abi").strip()
    compatible = [element for element in metadata["elements"]
                  if any(f["filterType"] == "ABI" and f["value"] == abi
                         for f in element["filters"])]
    if len(compatible) != 1:
        raise RuntimeError(f"Expected one debug APK for emulator ABI {abi}")
    apk = metadata_file.parent / compatible[0]["outputFile"]
    test_apk = ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
    if not args.native_only:
        device("install", "-r", "-t", str(apk), name="install-app", timeout=180)
        device("install", "-r", "-t", str(test_apk), name="install-tests", timeout=180)
    device("shell", "appops", "set", "com.danieldk.splatevpn", "ACTIVATE_VPN",
           "allow", name="emulator-vpn-permission")
    runner = "com.danieldk.splatevpn.test/androidx.test.runner.AndroidJUnitRunner"

    def require_tests(result, name):
        if ("FAILURES!!!" in result or "OK (" not in result or "INSTRUMENTATION_FAILED" in result
                or "INSTRUMENTATION_STATUS_CODE: -3" in result
                or "INSTRUMENTATION_STATUS_CODE: -4" in result):
            print("\n".join(result.splitlines()[-45:]))
            raise RuntimeError(f"Android assertions failed or skipped; see {output / (name + '.log')}")
        print("\n".join(result.splitlines()[-4:]), flush=True)

    classes = args.classes
    if args.service_failover:
        classes += ",com.danieldk.splatevpn.vpn.BalancerServiceFailoverTest"
    if not args.native_only:
        result = device("shell", "am", "instrument", "-w", "-r", "-e", "class",
                        classes, runner, name="runtime", timeout=600)
        require_tests(result, "runtime")
    if args.native_antidpi:
        native_class = "com.danieldk.splatevpn.data.SubscriptionIgareckRuntimeTest"
        activation_log = output / "native-activation.log"
        with activation_log.open("w", encoding="utf-8") as stream:
            bootstrap = None
            bootstrap_stream = None
            process = subprocess.Popen([adb, "-s", args.serial, "shell", "am", "instrument",
                "-w", "-r", "-e", "class", native_class + "#activateUsbWorkerOnEmulator", runner],
                cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT)
            try:
                deadline = time.monotonic() + 45
                while process.poll() is None:
                    progress = activation_log.read_text(encoding="utf-8", errors="replace")
                    if "networkqa_usb=ready" in progress:
                        # The provider emits a one-use script directly into the emulator shell.
                        # Do not print or persist its capability-bearing script text.
                        bootstrap_stream = (output / "native-shell-start.log").open("w", encoding="utf-8")
                        bootstrap = subprocess.Popen([adb, "-s", args.serial, "shell",
                            "content read --uri content://com.danieldk.splatevpn.usb/start | sh"],
                            cwd=ROOT, stdout=bootstrap_stream, stderr=subprocess.STDOUT)
                        break
                    if time.monotonic() >= deadline:
                        raise RuntimeError("Native activation did not become ready")
                    time.sleep(0.1)
                process.wait(timeout=45)
            finally:
                if process.poll() is None:
                    process.terminate()
                    process.wait(timeout=10)
                # The worker deliberately detaches from the bootstrap shell. Its authenticated
                # activation receipt is authoritative; the outer shell can keep waiting forever.
                if bootstrap is not None and bootstrap.poll() is None:
                    bootstrap.terminate()
                    bootstrap.wait(timeout=10)
                if bootstrap_stream is not None:
                    bootstrap_stream.close()
        require_tests(activation_log.read_text(encoding="utf-8", errors="replace"), "native-activation")
        methods = ["temporaryNativeStrategyCarriesLargePayloadAndStops",
                   "cancellingNativeBorrowStopsOnlyTemporaryStrategy",
                   "existingNativeStrategyIsBorrowedWithoutRestartOrStop"]
        native = device("shell", "am", "instrument", "-w", "-r", "-e", "class",
            ",".join(native_class + "#" + method for method in methods), runner,
            name="native-runtime", timeout=180)
        require_tests(native, "native-runtime")
    print(f"PASS: Android fixture runtime checks; logs: {output}")
    print("Censored ISP behavior is not verified by local fixtures.")


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, subprocess.TimeoutExpired) as error:
        print(str(error), file=sys.stderr)
        sys.exit(1)
