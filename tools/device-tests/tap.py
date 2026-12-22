import io,re,subprocess,sys,os,time
sys.stdout=io.TextIOWrapper(sys.stdout.buffer,encoding="utf-8")
ADB=os.path.expandvars(r"%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"); D=sys.argv[1]
def sh(c): return subprocess.run([ADB,"-s",D,"shell",c],capture_output=True,text=True,encoding="utf-8",errors="replace").stdout
def dump():
    sh("uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1"); x=sh("cat /data/local/tmp/ui.xml; rm -f /data/local/tmp/ui.xml"); return x
def nodes(x): return [(m[1] or m[2],tuple(map(int,m.groups()[2:]))) for m in re.finditer(r'<node[^>]*? text="([^"]*)"[^>]*? content-desc="([^"]*)"[^>]*? bounds="\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]"',x)]
for a in sys.argv[2:]:
    if a=="list":
        print(" | ".join(dict.fromkeys(t for t,_ in nodes(dump()) if t))); continue
    if a.startswith("sleep"): time.sleep(float(a[5:])); continue
    if a.startswith("swipe"): sh("input swipe 600 1900 600 700 250"); time.sleep(.6); continue
    ok=False
    for i in range(8):
        for t,b in nodes(dump()):
            if t.strip().lower()==a.lower():
                sh(f"input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}"); ok=True; break
        if ok: break
        sh("input swipe 300 1900 300 900 250"); time.sleep(.5)
    print(("tapped " if ok else "NOT FOUND ")+a); time.sleep(1.2)
