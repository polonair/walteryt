"""Verify app data and playback survive the preview.18 package upgrade."""
import re
import subprocess as sp
import time
import xml.etree.ElementTree as ET

pkg = "top.polonair.walteryt"

def shell(*args):
    return sp.check_output(["adb", "shell", *args], text=True, timeout=30).strip()

def launch(show_settings=False):
    shell("am", "force-stop", pkg)
    shell("input", "keyevent", "KEYCODE_HOME")
    args = ["am", "start", "-W", "-n", pkg + "/.MainActivity"]
    if show_settings:
        args.extend(["--ez", "show_settings", "true"])
    result = shell(*args)
    print("Explicit launch:", result, flush=True)
    time.sleep(2)
    top = shell("dumpsys", "activity", "top")
    print("Top after explicit launch:", top[:500], flush=True)
    if pkg + "/.MainActivity" not in top:
        print("Launcher fallback:", shell("monkey", "-p", pkg, "-c", "android.intent.category.LAUNCHER", "1"), flush=True)
        time.sleep(2)

def find(pattern, tap=False, timeout=45):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        time.sleep(.5)
        shell("uiautomator", "dump", "/sdcard/view.xml")
        try:
            root = ET.fromstring(shell("cat", "/sdcard/view.xml"))
        except ET.ParseError:
            continue
        nodes = list(reversed(list(root.iter("node"))))
        wait_button = next((node for node in nodes
                            if node.get("text", "").casefold() in {"wait", "ожидать"}
                            and node.get("enabled") == "true"), None)
        if wait_button is not None:
            left, top, right, bottom = map(int, re.findall(r"\d+", wait_button.get("bounds")))
            shell("input", "tap", str((left + right) // 2), str((top + bottom) // 2))
            time.sleep(2)
            continue
        for node in nodes:
            for value in (node.get("text", ""), node.get("content-desc", "")):
                if value and re.fullmatch(pattern, value, re.I) and node.get("enabled") == "true":
                    if tap:
                        x, y, a, b = map(int, re.findall(r"\d+", node.get("bounds")))
                        point = (str((x + a) // 2), str((y + b) // 2))
                        shell("input", "tap", *point)
                    return value
    log = shell("logcat", "-d", "-t", "500")
    relevant = "\n".join(line for line in log.splitlines()
                          if pkg in line or "AndroidRuntime" in line or "ActivityManager" in line)
    raise RuntimeError((pattern, shell("cat", "/sdcard/view.xml 2>/dev/null || true"),
                        shell("dumpsys", "activity", "top")[-1200:], relevant[-5000:]))

def click(value):
    return find(re.escape(value), True)

def seek_to_fraction(description, fraction):
    shell("uiautomator", "dump", "/sdcard/view.xml")
    root = ET.fromstring(shell("cat", "/sdcard/view.xml"))
    node = next(item for item in root.iter("node") if item.get("content-desc") == description)
    left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
    y = str((top + bottom) // 2)
    shell("input", "swipe", str(left + 8), y, str(left + int((right - left) * fraction)), y, "300")

def capture(name):
    with open(name + ".png", "wb") as file:
        sp.run(["adb", "exec-out", "screencap", "-p"], stdout=file, check=True)

def time_seconds(stamp):
    minutes, seconds = stamp.split(" / ", 1)[0].split(":")
    return int(minutes) * 60 + int(seconds)

assert "versionCode=18 " in shell("dumpsys", "package", pkg)
launch()
find("Версия 0\\.1\\.2-preview\\.18 · Сборка 18")
click("Открыть очередь")
find("Сигнал маяка")
click("Сначала короткие")
find("Сначала длинные")
click("Сигнал маяка")
click("Гарнитура · перемотка")
find("Гарнитура · выпуски")
click("1.0×")
click("1.2×")
click("Готово")
seek_to_fraction("Позиция воспроизведения", .6)
stamp = find(r"0:[0-9]{2} / 1:30")
assert time_seconds(stamp) >= 40, stamp
capture("preview18-player")
click("К очереди")
time.sleep(1)

sp.run(["adb", "install", "-r", "Preview19.apk"], check=True)
assert "versionCode=19 " in shell("dumpsys", "package", pkg)
launch(show_settings=True)
find("Версия 0\\.1\\.2-preview\\.19 · Сборка 19")
launch()
screen = find("Открыть очередь|Далее")
if screen == "Открыть очередь":
    click("Открыть очередь")
find("Далее")
find("Сортировка: Сначала длинные")
find("Открытие сезона")
click("Сигнал маяка")
find("Скорость воспроизведения")
persisted = find(r"0:[0-9]{2} / 1:30")
assert abs(time_seconds(persisted) - time_seconds(stamp)) <= 3, (stamp, persisted)
capture("preview19-player")
prefs = shell("run-as", pkg, "cat", "shared_prefs/queue.xml")
assert re.search(r'<boolean name="offline-fixture\.skip" value="true"', prefs), prefs
assert re.search(r'<int name="speed" value="12"', prefs), prefs
assert re.search(r'<string name="offline-fixture">LONGEST</string>', prefs), prefs

click("Продолжить")
time.sleep(2)
session = shell("dumpsys", "media_session")
assert "Сигнал маяка" in session and "speed=1.2," in session, session[-4000:]
shell("input", "keyevent", "KEYCODE_HOME")
shell("cmd", "statusbar", "expand-notifications")
time.sleep(1)
capture("preview-upgrade-media")
notice = shell("dumpsys", "notification", "--noredact")
assert any(pkg in record and "android.mediaSession" in record and "Сигнал маяка" in record
           for record in notice.split("NotificationRecord(")), "Missing upgraded media card"
with open("preview-upgrade-media.txt", "w") as file:
    file.write(session + "\n" + notice)
print("Preview.18 data, playback settings, position, queue, and media card survived upgrade")
