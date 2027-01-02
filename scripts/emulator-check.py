#!/usr/bin/env python3
"""Drives the optimised app in an Android emulator: record, pause, kill, continue, stop, every page.
Usage: emulator-check.py APK FOLDER_FOR_PICTURES"""
import pathlib, random, re, subprocess, sys, time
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


def back():
    shell("input keyevent BACK")
    time.sleep(1.5)


def seen(text):
    return any(text in t for t, _ in nodes())


def walk(n):
    global step, lat
    for _ in range(n):
        step += 1
        lat += 0.0003
        adb("emu", "geo", "fix", f"{8.0 + step * 0.0002:.5f}", f"{lat:.5f}", str(40 + step * 3 % 80))
        time.sleep(1)


def walk_back(n, side=0.0):
    global step, lat
    for _ in range(n):
        step -= 1
        lat -= 0.0003
        adb("emu", "geo", "fix", f"{8.0 + step * 0.0002 + side:.5f}", f"{lat:.5f}", "45")
        time.sleep(1)


def wobble(seconds):
    """A phone that lies still while GPS wanders around it."""
    for _ in range(seconds):
        adb("emu", "geo", "fix", f"{8.0 + step * 0.0002 + random.uniform(-1, 1) * 0.0001:.6f}", f"{lat + random.uniform(-1, 1) * 0.00006:.6f}", "50")
        time.sleep(1)


def metres():
    return float(shell(f"sqlite3 /data/data/{APP}/databases/tracks.db 'SELECT metres FROM tracks ORDER BY last DESC LIMIT 1'", check=False).strip() or 0)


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

# All of Germany on screen, so there is nearly always some rain to see.
tap("Karte", exact=True)
time.sleep(10)
tap("Ebenen", exact=True)
a, b, c, d = find("Regenradar", exact=True, scroll=2)
shell(f"input tap 940 {(b + d) // 2 + 20}")
time.sleep(60)
picture("1b-regenradar")
tap("Regenradar ausschalten")
tap("Aufnahme", exact=True)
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
find("Beenden", wait=40)
before = points()
walk(25)
after = points()
print("Pause:", held, "vor/nach Abbruch:", before, after)
picture("3b-fortgesetzt")
wobble(120)
lying = metres()
wobble(60)
jitter = metres() - lying
print(f"Im Stillstand gezählt: {jitter:.1f} m")
picture("3b2-steht")
tap("Karte", exact=True)
time.sleep(10)
picture("3c-karte-aufnahme")
tap("Mitdrehen", exact=True)
walk(30)
time.sleep(5)
picture("3c2-mitdrehen")
shell("cmd statusbar expand-notifications")
time.sleep(3)
picture("3d-mitteilung")
shell("cmd statusbar collapse")
time.sleep(1)
tap("Aufnahme", exact=True)
tap("Beenden", exact=True)
find("Geschafft!")
time.sleep(4)
picture("3e-geschafft")
tap("Fertig", exact=True)
time.sleep(2)

tap("Karte", exact=True)
time.sleep(12)
picture("4-karte")
tap("Ebenen", exact=True)
time.sleep(1)
picture("4b-ebenen")
tap("Gelände", exact=True)
tap("Tempofarben", exact=True)
a, b, c, d = find("Tempofarben", exact=True)
shell(f"input tap 940 {(b + d) // 2 + 20}")
back()
tap("3D einschalten")
time.sleep(12)
picture("5-karte-3d-tempo-gelaende")
tap("Ebenen", exact=True)
tap("Straßen", exact=True)
tap("Heatmap", exact=True)
back()
time.sleep(10)
picture("5b-heatmap")
tap("3D ausschalten")
tap("Abspielen", exact=True)
time.sleep(8)
picture("5b2-abspielen")
tap("Beenden", exact=True)
time.sleep(1)
tap("Werkzeuge", exact=True)
picture("5b3-werkzeuge")
tap("Messen", exact=True)
for x, y in ((300, 700), (600, 900), (500, 1300)):
    shell(f"input tap {x} {y}")
    time.sleep(4)
picture("5b4-messen")
tap("Beenden", exact=True)
time.sleep(3)
a, b, c, d = find("Ganz zeigen")
shell(f"input tap {(a + c) // 2} {(b + d) // 2}")
time.sleep(4)
shell("input swipe 470 1000 470 1000 1500")
find("Wann war ich hier?")
time.sleep(4)
picture("5b5-hier")
back()
tap("Ebenen", exact=True)
tap("Farbe je Jahr", exact=True)
find("Regenradar", exact=True)
picture("5b6-ebenen")
back()
time.sleep(2)
shell("input swipe 400 2050 400 900 300")
time.sleep(4)
tap("Tag", exact=True)
time.sleep(6)
picture("5b8-tag")
shell("input swipe 400 1350 400 2250 300")
time.sleep(2)
tap("Tag schließen")
time.sleep(2)
tap("Strecken auswählen")
time.sleep(1)
tap("Gerät", exact=True)
time.sleep(2)
picture("5c-strecken")
back()
shell(f"am force-stop {APP}")
shell(f"am start -W -n {APP}/.MainActivity")
tap("Karte", exact=True, wait=40)
time.sleep(12)
picture("5d-karte-nach-neustart")
tap("Abfliegen", exact=True)
time.sleep(5)
picture("5e-flug")
time.sleep(6)
picture("5f-flug-spaeter")
a, b, c, d = find("Stelle im Flug")
shell(f"input tap {(a + c) // 2} {(b + d) // 2}")
time.sleep(12)
picture("5g-flug-mitte")
tap("Beenden", exact=True)
time.sleep(2)
shell("input swipe 400 2050 400 900 300")
find("In Bewegung")
time.sleep(4)
picture("6-blatt")
find("Höhenrelief", scroll=6)
time.sleep(3)
picture("6b-relief")
tap("Bild teilen", scroll=8, exact=True)
tap("Teilen", exact=True)
time.sleep(25)
picture("6c-teilen")
for i, f in enumerate(shell(f"find /data/data/{APP}/cache -name '*.png' -o -path '/data/data/{APP}/cache/*' -name '*.jpg'", check=False).split()):
    (OUT / f"6d-bild-{i}{pathlib.Path(f).suffix}").write_bytes(adb("exec-out", "cat", f))
back()
tap("Statistik", exact=True)
find("Dauer", wait=30)
picture("7-strecke")
tap("Tage", exact=True)
find("Ziele")
picture("7b-tage")
find("Jahresgebirge", scroll=4)
time.sleep(3)
picture("7c-jahresgebirge")

# Follow the way back to its start, leave it, and cut the new recording.
tap("Karte", exact=True)
time.sleep(8)
shell("input swipe 400 2050 400 900 300")
tap("Diesem Weg folgen", scroll=3)
time.sleep(4)
tap("Richtung umkehren")
time.sleep(4)
picture("7d-folgen")
tap("Aufnahme", exact=True)
tap("Aufnahme starten", scroll=4)
walk_back(25)
find("Noch ")
picture("7e-folgen-aufnahme")
tap("Karte", exact=True)
walk_back(12, side=0.003)
find("neben dem Weg")
picture("7f-neben-dem-weg")
tap("Aufnahme", exact=True)
tap("Beenden", exact=True)
find("Geschafft!")
tap("Auf der Karte", exact=True)
time.sleep(5)
tap("Folgen beenden")
shell("input swipe 400 2050 400 900 300")
time.sleep(2)
tap("Kürzen", exact=True, scroll=12)
a, b, c, d = find("Zieh an beiden Enden")
shell(f"input swipe 90 {b - 70} 480 {b - 70} 800")
time.sleep(3)
picture("7g-kuerzen")
before_cut = metres()
tap("Kürzen", exact=True)
tap("Kürzen", exact=True)
time.sleep(4)
picture("7g2-gekuerzt")
print("Gekürzt:", before_cut, "->", metres())
tap("Werkzeuge", exact=True)
tap("Karten offline", exact=True)
tap("Ausschnitt speichern")
find("Gespeichert, ", wait=150)
picture("7h-offline")
back()
tap("Konto", exact=True)
time.sleep(2)
picture("8-konto")
tap("Hintergrund-Check", exact=True)
time.sleep(1)
picture("8b-check")
back()
for name in ("Aufnahme", "Kilometer", "Letzte Strecke", "Ziele", "Aktive Tage", "Rückblick"):
    shell(f"am start -W -n {APP}/.MainActivity")
    if not seen("Widgets"):
        tap("Anzeige", exact=True)
        find("Widgets", scroll=4)
    for _ in range(4):
        hit = [b for t, b in nodes() if t == name and b[3] < 2150 and b[0] < 1000]
        if hit:
            break
        row = find("Widgets", exact=True)
        shell(f"input swipe 900 {row[3] + 170} 300 {row[3] + 170} 300")
        time.sleep(1)
    if not hit:
        print("Widget-Knopf fehlt:", name)
        continue
    a, b, c, d = hit[-1]
    shell(f"input tap {(a + c) // 2} {(b + d) // 2}")
    time.sleep(3)
    if name == "Aufnahme":
        picture("9-widget-dialog")
    for word in ("Add to home screen", "Add automatically", "Add"):
        if seen(word):
            tap(word)
            break
    time.sleep(2)
shell("input keyevent HOME")
time.sleep(4)
picture("9b-widgets")
shell("input swipe 900 1200 100 1200 200")
time.sleep(2)
picture("9c-widgets")
print("Widgets:", shell("dumpsys appwidget | grep -c 'provider=.*lh2gpx'", check=False).strip())

log = adb("logcat", "-d").decode(errors="replace")
(OUT / "logcat.txt").write_text("\n".join(l for l in log.splitlines() if "lh2gpx" in l.lower() or "AndroidRuntime" in l or "maplibre" in l.lower() or "Mbgl" in l))
if re.search(r"FATAL EXCEPTION[\s\S]{0,400}" + re.escape(APP), log) or f">>> {APP} <<<" in log:
    raise SystemExit("Die App ist abgestürzt, siehe logcat.txt")
assert jitter < 5, "Zittern im Stillstand zählt als Strecke"
if None not in (first, held, before, after):
    assert first[0] >= 2, "keine Punkte aufgezeichnet"
    assert held[0] <= first[0] + 2, "Punkte trotz Pause"
    assert after[0] > before[0], "nach dem Abbruch keine neuen Punkte"
    assert after[1] == 1 and after[2] == 1, "Aufnahme oder Pause nicht fortgeführt"
else:
    raise SystemExit("Datenbank nicht lesbar")
print("PASS")
