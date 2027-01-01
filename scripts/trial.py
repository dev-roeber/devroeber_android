import subprocess, sys, time, pathlib
def sh(c): return subprocess.run(["adb","shell",c],capture_output=True,timeout=120).stdout.decode()
APP="de.roeber.lh2gpx"
out=pathlib.Path("pictures"); tag=sys.argv[1]
import re
def tap(t):
    for _ in range(8):
        sh("uiautomator dump /sdcard/u.xml"); x=sh("cat /sdcard/u.xml")
        m=re.search(r'text="%s"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"'%t,x)
        if m:
            a,b,c,d=map(int,m.groups()); sh(f"input tap {(a+c)//2} {(b+d)//2}"); return
        time.sleep(1)
    print("fehlt",t)
for v in sys.argv[2:]:
    sh(f"am force-stop {APP}; echo {v} > /data/data/{APP}/files/trial; chmod 666 /data/data/{APP}/files/trial")
    sh("logcat -c")
    sh(f"am start -W -n {APP}/.MainActivity"); tap("Karte"); time.sleep(4); tap("Straßen"); time.sleep(9)
    (out/f"t-{tag}-{v}.png").write_bytes(subprocess.run(["adb","exec-out","screencap","-p"],capture_output=True).stdout)
    print(tag,v,[l for l in sh("logcat -d").splitlines() if "bgl" in l and (" E " in l or " W " in l)][:6])
