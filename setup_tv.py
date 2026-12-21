"""Put "Jarvis on TV" on the Google TV box and switch the feature on in Jarvis.

  .venv\\Scripts\\python tv\\setup_tv.py <tv-ip>[:adb-port] [--demo]

Needs adb access to the box (Developer options > Wireless debugging; the box must be on Wi-Fi for that).
Steps (each was tested on an Android TV 14 emulator):
  1. adb connect, install the app
  2. allow it to draw over other apps, and save that right away (else a reboot within ~30 min forgets it)
  3. pair it with Jarvis (the token in config.json tv_overlay.token; never printed)
  4. check it answers on port 47830 from this PC
  5. config.json: tv_overlay.host = the box, enabled = true  (restart Jarvis afterwards)
--demo also shows the built-in test card on the TV (only when someone is watching!).
"""
import json
import os
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
ADB = os.path.expandvars(r"%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe")
APK = HERE / "app" / "build" / "outputs" / "apk" / "release" / "app-release.apk"
PKG = "com.home.jarvisoverlay"


def adb(*args, check=True):
    r = subprocess.run([ADB, "-s", SERIAL, *args], capture_output=True, text=True, timeout=120)
    out = (r.stdout + r.stderr).strip()
    if check and r.returncode != 0:
        sys.exit(f"adb {' '.join(a if 'token' not in a else '<token>' for a in args[:3])} failed: {out}")
    return out


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    global SERIAL
    target = sys.argv[1]
    host = target.split(":")[0]
    SERIAL = target if ":" in target else f"{target}:5555"
    test_serial = os.environ.get("TV_ADB_SERIAL")  # tests only: an emulator already attached to adb
    if test_serial:
        SERIAL = test_serial
    cfg_path = ROOT / "config.json"
    cfg = json.loads(cfg_path.read_text(encoding="utf-8"))
    t = cfg.get("tv_overlay") or {}
    token = t.get("token")
    if not token:
        sys.exit("config.json has no tv_overlay.token")

    print("1. connecting to", SERIAL)
    out = "connected" if test_serial else subprocess.run([ADB, "connect", SERIAL], capture_output=True, text=True, timeout=30).stdout
    if "connected" not in out:
        sys.exit(f"   couldn't connect ({out.strip()}). Turn on Wireless debugging on the box (on Wi-Fi) and pair it first.")
    model = adb("shell", "getprop", "ro.product.model")
    release = adb("shell", "getprop", "ro.build.version.release")
    print(f"   {model}, Android {release}")
    print("   installing", APK.name)
    print("  ", adb("install", "-r", str(APK)).splitlines()[-1])

    print("2. allowing it to draw over other apps")
    adb("shell", "appops", "set", PKG, "SYSTEM_ALERT_WINDOW", "allow")
    adb("shell", "appops", "write-settings")
    print("  ", adb("shell", "appops", "get", PKG, "SYSTEM_ALERT_WINDOW").split(";")[0])
    # lets the app see what's playing (title, position) for "who's in this?" and "how long is left?"
    ok = False
    for _ in range(5):   # right after an install Android may not know the component yet
        adb("shell", "cmd", "notification", "allow_listener", f"{PKG}/{PKG}.MediaWatch", check=False)
        ok = f"{PKG}/{PKG}.MediaWatch" in adb("shell", "settings", "get", "secure", "enabled_notification_listeners", check=False)
        if ok:
            break
        time.sleep(2)
    print("   media info:", "allowed" if ok else "NOT allowed (what's-playing questions won't work)")

    # lets the app read the words on screen when asked ("what's this?" on a page where nothing is playing yet)
    svc = f"{PKG}/{PKG}.ScreenText"
    have = adb("shell", "settings", "get", "secure", "enabled_accessibility_services", check=False).strip()
    if svc not in have:
        new = svc if have in ("", "null") else f"{have}:{svc}"
        adb("shell", "settings", "put", "secure", "enabled_accessibility_services", new, check=False)
    adb("shell", "settings", "put", "secure", "accessibility_enabled", "1", check=False)
    time.sleep(1)
    ok = svc in adb("shell", "settings", "get", "secure", "enabled_accessibility_services", check=False)
    print("   screen reading:", "allowed" if ok else "NOT allowed (turn on 'Jarvis on TV' in Settings > Accessibility)")

    print("3. pairing with Jarvis")
    adb("shell", "am", "start", "-n", f"{PKG}/.MainActivity", "--es", "token", token)
    time.sleep(4)

    print("4. checking it answers from this PC")
    ping = None
    for _ in range(10):
        try:
            with urllib.request.urlopen(f"http://{host}:47830/v1/ping", timeout=3) as r:
                ping = json.loads(r.read())
            break
        except Exception as e:
            ping = {"error": str(e)}
            time.sleep(2)
    print("  ", ping)
    if not (ping.get("ok") and ping.get("paired") and ping.get("overlay")):
        sys.exit("   not ready - see the status screen on the TV (Jarvis on TV app)")

    print("5. switching it on in Jarvis")
    t.update(host=host, enabled=True)
    cfg["tv_overlay"] = t
    cfg_path.write_text(json.dumps(cfg, indent=2, ensure_ascii=False), encoding="utf-8")
    print("   done - restart Jarvis to use it")
    adb("shell", "input", "keyevent", "KEYCODE_HOME", check=False)  # leave the box on its home screen

    if "--demo" in sys.argv:
        req = urllib.request.Request(f"http://{host}:47830/v1/event", b'{"type":"demo"}',
                                     {"Content-Type": "application/json", "X-Jarvis-Token": token}, method="POST")
        print("   demo card:", urllib.request.urlopen(req, timeout=3).read().decode())


if __name__ == "__main__":
    main()
