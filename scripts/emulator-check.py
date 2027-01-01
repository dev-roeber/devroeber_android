#!/usr/bin/env python3
"""Drives the optimised app in an Android emulator: record, pause, kill, continue, stop, every page.
Usage: emulator-check.py APK FOLDER_FOR_PICTURES"""
import pathlib, re, subprocess, sys, time
import xml.etree.ElementTree as ET

APK, OUT = sys.argv[1], pathlib.Path(sys.argv[2])
APP = "de.roeber.lh2gpx"
OUT.mkdir(parents=True, exist_ok=True)
step, lat = 0, 53.19


def adb(*args, check=True):
    r = subprocess.run(["adb", *args], capture_output=True, timeout=180)
    if check and r.returncode:
        raise SystemExit(f"adb {' '.join(args)}: {r.stdout.decode()} {r.stderr.decode()}")
    return r.stdout


def shell(cmd, check=True):
    return adb("shell", cmd, check=check).decode(errors="replace")


def nodes():
    for _ in range(5):
        shell("uiautomator dump /sdcard/ui.xml", check=False)
        raw = shell("cat /sdcard/ui.xml", check=False)
        if raw.startswith("<?xml"):
            return [(n.get("text") or n.get("content-desc") or "", [int(v) for v in re.findall(r"\d+", n.get("bounds"))]) for n in ET.fromstring(raw).iter("node")]
        time.sleep(1)
    return []


def picture(name):
    (OUT / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p"))


def find(text, wait=20, scroll=0, exact=False):
    end, tries = time.time() + wait, 0
    while True:
        seen = nodes()
        for t, b in seen:
            if (t == text if exact else text in t) and b[3] > b[1]:
                return b
        if any("isn't responding" in t for t, _ in seen):
            tap("Wait")
        elif tries < scroll:
            shell("input swipe 500 1500 500 700 300")
            tries += 1
        elif time.time() > end:
            picture("fehler")
            raise SystemExit(f"'{text}' fehlt. Sichtbar: {[t for t, _ in seen if t]}")
        time.sleep(0.5)


def tap(text, **how):
    a, b, c, d = find(text, **how)
    shell(f"input tap {(a + c) // 2} {(b + d) // 2}")
    time.sleep(1)


def walk(n):
    global step, lat
    for _ in range(n):
        step += 1
        lat += 0.0003
        adb("emu", "geo", "fix", f"{8.0 + step * 0.0002:.5f}", f"{lat:.5f}", str(10 + step % 9))
        time.sleep(1)


def pid():
    return shell(f"pidof {APP}", check=False).strip()


def points():
    """Number of stored points, straight from the database."""
    rows = shell(f"sqlite3 /data/data/{APP}/databases/tracks.db 'SELECT COUNT(*),COUNT(DISTINCT track),MAX(part) FROM fixes'", check=False).strip()
    return [int(v) for v in rows.split("|")] if re.fullmatch(r"\d+\|\d+\|\d+", rows) else None


adb("root", check=False)
time.sleep(3)
adb("wait-for-device")
adb("install", "-r", APK)
for p in ("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "ACCESS_BACKGROUND_LOCATION", "POST_NOTIFICATIONS", "ACTIVITY_RECOGNITION"):
    shell(f"pm grant {APP} android.permission.{p}")
shell(f"dumpsys deviceidle whitelist +{APP}")
shell("settings put secure location_mode 3; settings put global window_animation_scale 0")
adb("logcat", "-c", check=False)
print(shell(f"am start -W -n {APP}/.MainActivity"))
find("Aufnahme", wait=60)
picture("1-start")

tap("Aufnahme starten", scroll=4)
walk(35)
first = points()
print("Punkte:", first)
picture("2-aufnahme")
tap("Pause", scroll=4, exact=True)
walk(8)
held = points()
picture("3-pause")
tap("Weiter", scroll=4, exact=True)
walk(12)

old = pid()
shell(f"kill -9 {old}", check=False)
shell("input keyevent HOME")
for _ in range(60):
    if pid() and pid() != old:
        break
    time.sleep(1)
print("Neustart nach Abbruch:", old, "->", pid() or "nicht von selbst")
shell(f"am start -W -n {APP}/.MainActivity")
find("Aufnahme stoppen", wait=40, scroll=4)
before = points()
walk(25)
after = points()
print("Pause:", held, "vor/nach Abbruch:", before, after)
tap("Aufnahme stoppen", scroll=4)
time.sleep(2)

tap("Karte", exact=True)
time.sleep(12)
picture("4-karte")
tap("Tempo", scroll=3, exact=True)
tap("3D", exact=True)
time.sleep(10)
picture("5-karte-3d-tempo")
tap("Gelände", exact=True)
time.sleep(10)
picture("5b-karte-gelaende")
tap("Straßen", exact=True)
shell(f"am force-stop {APP}")
shell(f"am start -W -n {APP}/.MainActivity")
tap("Karte", exact=True, wait=40)
time.sleep(12)
picture("5c-karte-nach-neustart")
tap("Statistik", exact=True)
find("Dauer", wait=30)
picture("6-strecke")
tap("Tage", exact=True)
find("Ziele")
picture("7-tage")
tap("Konto", exact=True)
time.sleep(2)
picture("8-konto")

log = adb("logcat", "-d").decode(errors="replace")
(OUT / "logcat.txt").write_text("\n".join(l for l in log.splitlines() if "lh2gpx" in l.lower() or "AndroidRuntime" in l or "maplibre" in l.lower() or "Mbgl" in l))
if re.search(r"FATAL EXCEPTION[\s\S]{0,400}" + re.escape(APP), log) or f">>> {APP} <<<" in log:
    raise SystemExit("Die App ist abgestürzt, siehe logcat.txt")
if None not in (first, held, before, after):
    assert first[0] >= 2, "keine Punkte aufgezeichnet"
    assert held[0] <= first[0] + 2, "Punkte trotz Pause"
    assert after[0] > before[0], "nach dem Abbruch keine neuen Punkte"
    assert after[1] == 1 and after[2] == 1, "Aufnahme oder Pause nicht fortgeführt"
else:
    raise SystemExit("Datenbank nicht lesbar")
print("PASS")
