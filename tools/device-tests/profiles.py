"""Revocation and dual-app prompts, on the emulator. Needs the manager running."""
import subprocess,os,time,re,sys
ADB=os.path.expandvars(r"%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"); D=sys.argv[1]; P="app.newzuku.compat.api13"
def sh(c): return subprocess.run([ADB,"-s",D,"shell",c],capture_output=True,text=True,encoding="utf-8",errors="replace").stdout.strip()
def logs(): return [l.split("COMPAT",1)[1].lstrip(" :") for l in sh("logcat -d -s COMPAT").splitlines() if "COMPAT" in l]
def tap(t,n=12):
    for _ in range(n):
        sh("uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1"); x=sh("cat /data/local/tmp/ui.xml")
        m=re.search(r'(?:text|content-desc)="'+t+r'"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',x)
        if m: a=list(map(int,m.groups())); sh(f"input tap {(a[0]+a[2])//2} {(a[1]+a[3])//2}"); return True
        time.sleep(.6)
    return False
# a clone profile, the kind dual-apps spaces are
u=sh("pm list users | grep -oE 'UserInfo\\{[0-9]+:nzclone' | grep -oE '[0-9]+'")
if not u:
    print(sh("pm create-user --profileOf 0 --user-type android.os.usertype.profile.CLONE nzclone")); u=sh("pm list users | grep -oE 'UserInfo\\{[0-9]+:nzclone' | grep -oE '[0-9]+'")
sh(f"am start-user -w {u}"); print("clone user", u, sh(f"pm install-existing --user {u} {P}")); time.sleep(2)
sh("logcat -c"); sh(f"am start --user {u} -n {P}/app.newzuku.compat.MainActivity --es mode request"); ok=tap("Always allow"); time.sleep(2)
print("dual app prompt shown:", ok, "|", [l for l in logs() if "request_permission" in l])
