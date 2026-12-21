"""Opt-in real DoH test on the isolated AWG QA emulator; never changes user DNS settings."""
from pathlib import Path
import os, subprocess
root=Path(__file__).resolve().parents[1]
adb=str(Path(os.environ['LOCALAPPDATA'])/'Android/Sdk/platform-tools/adb.exe')
result=subprocess.run([adb,'-s','emulator-5556','shell','am','instrument','-w','-r','-e','liveSmartDns','true','-e','class','com.danieldk.splatevpn.data.SmartDnsBootstrapNativeTest','com.danieldk.splatevpn.test/androidx.test.runner.AndroidJUnitRunner'],capture_output=True,text=True,timeout=60)
(root/'build/research/smartdns-android-runtime.log').write_text(result.stdout+'\n'+result.stderr,encoding='utf-8')
print(result.stdout)
if result.returncode or 'OK (1 test)' not in result.stdout:raise RuntimeError('Smart DNS runtime test failed')
