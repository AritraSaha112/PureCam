#!/usr/bin/env python3
"""Black-box check of the shrunk release APK: it starts, takes a photo and a Portrait photo, records."""
import os, re, subprocess, sys, time

PKG = "io.github.purecam"


def adb(*args, check=True):
    return subprocess.run(["adb", *args], check=check, capture_output=True, text=True).stdout


def nodes():
    for _ in range(5):
        adb("shell", "rm", "-f", "/sdcard/ui.xml", check=False)
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", check=False)
        xml = adb("shell", "cat", "/sdcard/ui.xml", check=False)
        if "<hierarchy" in xml:
            return xml
        time.sleep(1)
    raise SystemExit("could not read the screen")


def find(name):
    for m in re.finditer(r"<node [^>]*>", nodes()):
        n = m.group(0)
        if f'text="{name}"' in n or f'content-desc="{name}"' in n:
            x0, y0, x1, y1 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n).groups())
            return (x0 + x1) // 2, (y0 + y1) // 2
    return None


def tap(name, wait=2.0):
    for _ in range(10):
        # another app's "isn't responding" dialog; ours is left to fail the run
        screen = nodes().replace("&apos;", "'")
        if "isn't responding" in screen and "PureCam isn't" not in screen:
            wait_button = find("Wait")
            if wait_button:
                adb("shell", "input", "tap", str(wait_button[0]), str(wait_button[1]))
        p = find(name)
        if p:
            adb("shell", "input", "tap", str(p[0]), str(p[1]))
            time.sleep(wait)
            return p
        time.sleep(1)
    raise SystemExit(f"not on screen: {name}")


def files(ext):
    return [f for f in adb("shell", "ls", "/sdcard/DCIM/PureCam/", check=False).split() if f.endswith(ext) and not f.startswith(".")]


def wait_more(ext, before, what):
    for _ in range(90):
        if len(files(ext)) > before:
            print("ok:", what, files(ext)[-1])
            return
        time.sleep(1)
    shot("release_stuck")
    save_log()
    raise SystemExit(f"no file saved: {what}")


def save_log():
    os.makedirs("out", exist_ok=True)
    open("out/logcat_release.txt", "w").write(adb("logcat", "-d", check=False))
    pid = adb("shell", "pidof", PKG, check=False).strip()
    adb("shell", "su", "0", "kill", "-3", pid, check=False)
    time.sleep(3)
    open("out/threads_release.txt", "w").write(adb("shell", "su", "0", "sh", "-c", "'cat /data/anr/trace_* | tail -c 400000'", check=False))
    open("out/memory_release.txt", "w").write(adb("shell", "cat", "/proc/meminfo", check=False) + adb("shell", "dumpsys", "meminfo", PKG, check=False))


def shot(name):
    os.makedirs("out", exist_ok=True)
    with open(f"out/{name}.png", "wb") as f:
        f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, check=True).stdout)


for p in ("CAMERA", "RECORD_AUDIO"):
    adb("shell", "pm", "grant", PKG, f"android.permission.{p}")
adb("logcat", "-c")
adb("shell", "am", "start", "-W", "-n", f"{PKG}/.MainActivity")
time.sleep(6)
shot("release_start")
n = len(files(".jpg"))
tap("Take photo", 1)
wait_more(".jpg", n, "release photo")
time.sleep(3)
tap("Portrait", 4)
n = len(files(".jpg"))
tap("Take photo", 1)
wait_more(".jpg", n, "release portrait photo (ML Kit)")
time.sleep(3)
shot("release_portrait")
tap("Photo", 3)
tap("Video", 4)
n = len(files(".mp4"))
p = tap("Start recording", 4)
adb("shell", "input", "tap", str(p[0]), str(p[1]))
wait_more(".mp4", n, "release video")
log = adb("logcat", "-d")
open("out/logcat_release.txt", "w").write(log)
bad = [l for l in log.splitlines() if "FATAL EXCEPTION" in l or f"ANR in {PKG}" in l or "ClassNotFoundException" in l and PKG in l]
# A failed segmenter is caught by the app and saves the plain photo, so look for it explicitly
bad += [l for l in log.splitlines() if "mlkit" in l.lower() and ("Exception" in l or " E " in l)]
if bad:
    print("\n".join(bad[:30]))
    sys.exit("release build logged errors")
print("release smoke test passed")
adb("shell", "am", "force-stop", PKG)
