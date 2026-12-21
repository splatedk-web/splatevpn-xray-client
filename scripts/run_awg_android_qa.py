"""Run isolated real-core AWG Android checks without using a subscription or a public server."""
from pathlib import Path
import json, os, queue, subprocess, threading
ROOT = Path(__file__).resolve().parents[1]
ADB = Path(os.environ.get('LOCALAPPDATA', ''))/'Android/Sdk/platform-tools/adb.exe'
SERIAL = os.environ.get('ANDROID_SERIAL','emulator-5556')
def adb(*args, **kwargs):
    result = subprocess.run([str(ADB),'-s',SERIAL,*args],**kwargs)
    if result.returncode: raise RuntimeError('ADB operation failed: '+args[0])
    return result
def main():
    if not SERIAL.startswith('emulator-'): raise RuntimeError('This routine is restricted to an isolated emulator')
    folder=ROOT/'app/build/outputs/apk/debug'
    metadata=json.loads((folder/'output-metadata.json').read_text(encoding='utf-8'))
    abi=adb('shell','getprop','ro.product.cpu.abi',capture_output=True,text=True).stdout.strip()
    if abi != 'x86_64': raise RuntimeError('The test peer requires an x86_64 emulator')
    apk=folder/next(item['outputFile'] for item in metadata['elements']
                    if any(f.get('filterType')=='ABI' and f.get('value')==abi for f in item['filters']))
    test=ROOT/'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk'
    adb('install','-r','-t',str(apk))
    adb('install','-r','-t',str(test))
    adb('shell','appops','set','com.danieldk.splatevpn','ACTIVATE_VPN','allow')
    if int(adb('shell','getprop','ro.build.version.sdk',capture_output=True,text=True).stdout.strip()) >= 33:
        adb('shell','pm','grant','com.danieldk.splatevpn','android.permission.POST_NOTIFICATIONS')
    adb('push',str(ROOT/'build/research/awg-fixture'),'/data/local/tmp/splate-awg-fixture')
    adb('shell','chmod','700','/data/local/tmp/splate-awg-fixture')
    peer=subprocess.Popen([str(ADB),'-s',SERIAL,'shell','/data/local/tmp/splate-awg-fixture'],stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True)
    lines=queue.Queue()
    threading.Thread(target=lambda:lines.put(peer.stdout.readline()),daemon=True).start()
    meta=None
    try:
        meta=json.loads(lines.get(timeout=15))
        commands=['shell','am','instrument','-w','-r','-e','awg_profile',meta['profile'],'-e','awg_certificate',meta['certificate'],
                  '-e','awg_full_service','true','-e','class',os.environ.get('SPLATE_ANDROID_QA_CLASSES','com.danieldk.splatevpn.vpn.AmneziaWgNativeTest,com.danieldk.splatevpn.ui.screens.AmneziaWgEditorTest,com.danieldk.splatevpn.vpn.TunnelSecurityNativeTest,com.danieldk.splatevpn.data.DatabaseMigrationTest'),
                  'com.danieldk.splatevpn.test/androidx.test.runner.AndroidJUnitRunner']
        result=adb(*commands,capture_output=True,text=True,timeout=180)
        log=ROOT/'build/research/awg-android-runtime.log';log.write_text(result.stdout+'\n'+result.stderr,encoding='utf-8')
        print(result.stdout)
        if 'FAILURES!!!' in result.stdout or 'OK (' not in result.stdout or 'INSTRUMENTATION_STATUS_CODE: -' in result.stdout:
            raise RuntimeError('Android runtime QA failed or skipped; see '+str(log))
        if 'AmneziaWgEditorTest' in commands[commands.index('class')+1]:
            image=adb('exec-out','run-as','com.danieldk.splatevpn','cat','cache/awg-editor-ru.png',capture_output=True).stdout
            (ROOT/'build/research/awg-editor-ru.png').write_bytes(image)
    finally:
        if meta and 'pid' in meta:
            try: adb('shell','kill','-TERM',str(int(meta['pid'])))
            except RuntimeError: print('Fixture cleanup unavailable: emulator disconnected')
        else:
            pids=adb('shell','pidof','splate-awg-fixture',capture_output=True,text=True).stdout.strip().split()
            for pid in pids:adb('shell','kill','-TERM',str(int(pid)))
        try:peer.wait(timeout=5)
        except subprocess.TimeoutExpired:peer.terminate()
if __name__=='__main__':main()
