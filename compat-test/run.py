"""Runs the compatibility checks against whichever Shizuku is installed on a device.

    python run.py SERIAL LABEL [--no-stress]

The manager has to be installed already. Its server is started from adb, the three test apps are
installed fresh, permission is granted by tapping the real prompt, and every result is written to
results/LABEL.txt so that two managers can be compared line by line.
"""
import os, re, subprocess, sys, time
from pathlib import Path

HERE = Path(os.path.abspath(__file__)).parent   # not resolve(): it undoes a short drive letter
ADB = os.environ.get("ADB") or os.path.expandvars(r"%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe")
MANAGER = "moe.shizuku.privileged.api"
serial, label = sys.argv[1], sys.argv[2]
stress = "--no-stress" not in sys.argv
out = []


def adb(*a, timeout=90, check=False):
    r = subprocess.run([ADB, "-s", serial, *a], capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=timeout)
    if check and r.returncode:
        raise SystemExit(f"adb {a}: {r.stdout}{r.stderr}")
    return r.stdout.strip()


def sh(cmd, **k): return adb("shell", cmd, **k)


def say(line):
    print(line, flush=True)
    out.append(line)


def server_pid(): return sh("pidof shizuku_server")


def start_server():
    path = sh(f"pm path {MANAGER}").splitlines()[0].replace("package:", "")
    abi = {"x86_64": "x86_64", "arm64-v8a": "arm64"}[sh("getprop ro.product.cpu.abi")]
    lib = path.rsplit("/", 1)[0] + f"/lib/{abi}/libshizuku.so"
    adb("shell", lib, timeout=60)
    time.sleep(4)
    return server_pid()


def logs(): return [l.split("COMPAT  :", 1)[-1].split("COMPAT:", 1)[-1].strip() for l in adb("logcat", "-d", "-s", "COMPAT").splitlines() if "COMPAT" in l and "beginning" not in l]


def run_mode(pkg, mode, n=0, timeout=90):
    adb("logcat", "-c")
    sh(f"am start -W -n {pkg}/app.newzuku.compat.MainActivity --es mode {mode} --ei n {n}")
    end = time.time() + timeout
    while time.time() < end:
        l = logs()
        if any(" DONE " in x for x in l):
            time.sleep(2)
            return [x for x in logs() if " EVENT " not in x]
        time.sleep(.5)
    return logs() + [f"{pkg} {mode} TIMEOUT"]


def tap_text(*texts, timeout=25):
    """Finds one of [texts] on the screen and taps it, the way a person answers the prompt."""
    end = time.time() + timeout
    while time.time() < end:
        sh("uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1")
        xml = sh("cat /data/local/tmp/ui.xml")
        for t in texts:
            m = re.search(r'text="' + t + r'"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml, re.I)
            if m:
                x1, y1, x2, y2 = map(int, m.groups())
                sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
                return t
        time.sleep(.7)
    return None


def globals_of(pid):
    """JNI global references of the server, from the runtime's own dump (needs adb root)."""
    sh("rm -f /data/local/tmp/trace.txt")
    t = sh(f"su 0 debuggerd -j {pid} | grep -m1 'JNI:'", timeout=60)
    m = re.search(r"globals=(\d+)", t)
    return int(m[1]) if m else None


say(f"# {label}: " + sh(f"dumpsys package {MANAGER} | grep -m1 versionName") + f", Android {sh('getprop ro.build.version.release')}")
pid = start_server()
say(f"server_starts {'PASS' if pid else 'FAIL'}")

for f in ("api11", "api12", "api13"):
    pkg = f"app.newzuku.compat.{f}"
    adb("uninstall", pkg)
    adb("install", "-t", str(HERE / f"app/build/outputs/apk/{f}/debug/app-{f}-debug.apk"), check=True)

    # The prompt, answered by hand: first refused, then allowed for good.
    for want, buttons in (("deny", ("Deny",)), ("allow", ("Always allow", "Allow all the time", "Allow"))):
        adb("logcat", "-c")
        sh(f"am start -W -n {pkg}/app.newzuku.compat.MainActivity --es mode request")
        tapped = tap_text(*buttons)
        time.sleep(1.5)
        got = [x for x in logs() if "request_permission" in x]
        ok = got and ("result=0 self=0" in got[0] if want == "allow" else "result=-1 self=-1" in got[0])
        say(f"{f} prompt_{want} {'PASS' if ok else 'FAIL'} {'' if ok else (tapped, got)}".rstrip())

    for line in run_mode(pkg, "all"):
        if " DONE " not in line:
            say(line)

pkg = "app.newzuku.compat.api13"

# A permanent grant survives a restart of the server, and an allowed app that is not running is
# started and handed the binder, which is what apps with a background feature rely on.
time.sleep(11)   # the config is written with a delay
sh(f"input keyevent HOME; am kill {pkg}; sleep 1; am kill {pkg}")
sh(f"kill $(pidof {pkg}) 2>/dev/null")
adb("logcat", "-c")
time.sleep(1)
start_server()
time.sleep(5)
ev = [x for x in logs() if "api13 EVENT binder_received" in x]
say(f"api13 app_woken_on_start {'PASS' if ev else 'FAIL'}")
say("api13 " + next((x.split(' ', 1)[1] for x in run_mode(pkg, "request") if "request_permission" in x), "request_permission FAIL") + " after restart")

# rish, the way a terminal uses it: with the files this manager exports, and with the ones people
# already exported from the original, which have to go on working.
import zipfile


def rish_check(name, apk):
    d = HERE / "results" / "rish"
    d.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(apk) as z:
        for f in ("rish", "rish_shizuku.dex"):
            (d / f).write_bytes(z.read("assets/" + f))
    sh("rm -rf /data/local/tmp/rish; mkdir -p /data/local/tmp/rish")
    for f in ("rish", "rish_shizuku.dex"):
        adb("push", str(d / f), f"/data/local/tmp/rish/{f}")
    sh("chmod 400 /data/local/tmp/rish/rish_shizuku.dex")
    # Five times over: which stream a line comes out of, and whether it does, used to be a race.
    r = sh("cd /data/local/tmp/rish; export RISH_APPLICATION_ID=com.android.shell; for i in 1 2 3 4 5; do "
           "sh rish -c 'id -u; echo to-err 1>&2; exit 5' </dev/null >../o 2>../e; "
           "echo \"exit=$? out=$(cat ../o) err=$(cat ../e)\"; done", timeout=60).splitlines()
    bad = [x for x in r if not re.fullmatch(r"exit=5 out=(2000|0) err=to-err", x.strip())]
    works = sum("2000" in x or "=0 " in x for x in r)
    say(f"{name} {'PASS' if len(r) == 5 and not bad else 'FAIL'} runs={len(r)} ran={works} wrong={len(bad)}{' e.g. ' + bad[0] if bad else ''}")


(HERE / "results").mkdir(exist_ok=True)
adb("pull", sh(f"pm path {MANAGER}").splitlines()[0].replace("package:", ""), str(HERE / "results" / "rish.apk"))
rish_check("rish_exported_now", HERE / "results" / "rish.apk")
original = next(iter(sorted((HERE.parent.parent / "reference").glob("shizuku-v13*.apk"))), None)
if original:
    rish_check("rish_exported_from_original", original)

# Taking the permission away while the app is closed has to end its daemon service too.
sh(f"am start -W -n {pkg}/app.newzuku.compat.MainActivity --es mode daemon")
time.sleep(5)
alive = sh("ps -A -o PID,ARGS | grep probe_d | grep -v grep")
say(f"api13 daemon_service {'PASS' if alive else 'FAIL'}")
sh("input keyevent HOME")
sh(f"kill $(pidof {pkg}) 2>/dev/null; am force-stop {pkg}")
time.sleep(1)
alive = sh("ps -A -o PID,ARGS | grep probe_d | grep -v grep")
say(f"api13 daemon_outlives_app {'PASS' if alive else 'FAIL'}")

if stress:
    pid = server_pid()
    sh(f"am start -W -n {pkg}/app.newzuku.compat.MainActivity"); time.sleep(2)
    for line in run_mode(pkg, "race", 15, 60):
        if "race" in line and "DONE" not in line: say(line)
    before = globals_of(pid)
    for line in run_mode(pkg, "leak", 4000, 240):
        if " leak " in line: say(line)
    after = globals_of(pid)
    for line in run_mode(pkg, "badservice", timeout=20):
        if "unstartable" in line: say(line)
    say(f"api13 server_references before={before} after_4000_commands={after}")
    say(f"server_survived {'PASS' if server_pid() == pid else 'FAIL'}")

(HERE / "results").mkdir(exist_ok=True)
(HERE / "results" / f"{label}.txt").write_text("\n".join(out) + "\n", encoding="utf-8")
print("\nFAILED:", sum(" FAIL" in l for l in out), "of", len(out) - 1)
