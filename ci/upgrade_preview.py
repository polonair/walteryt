"""Verify app data and playback survive the preview.18 package upgrade."""
import re
import subprocess as sp
import time
import xml.etree.ElementTree as ET

pkg = "top.polonair.walteryt"

def shell(*args):
    return sp.check_output(["adb", "shell", *args], text=True, timeout=30).strip()

def launch(show_settings=False, open_queue=False):
    shell("am", "force-stop", pkg)
    args = ["am", "start", "-S", "-W", "-f", "0x10008000", "-n", pkg + "/.MainActivity"]
    if show_settings:
        args.extend(["--ez", "show_settings", "true"])
    if open_queue:
        args.extend(["--ez", "ci_open_queue", "true"])
    result = shell(*args)
    print("Explicit launch:", result, flush=True)
    time.sleep(2)

def launch_queue():
    launch()
    click("Открыть очередь")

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
    log = shell("logcat", "-d", "-t", "5000")
    relevant = "\n".join(line for line in log.splitlines()
                          if any(tag in line for tag in
                                 (pkg, "AndroidRuntime", "ActivityManager", "ActivityTaskManager", "SQLite", "Room")))
    with open("preview-find-failure.xml", "w") as file:
        file.write(shell("cat", "/sdcard/view.xml 2>/dev/null || true"))
    capture("preview-find-failure")
    raise RuntimeError((pattern, shell("cat", "/sdcard/view.xml 2>/dev/null || true"),
                        shell("dumpsys", "activity", "top")[-1200:], relevant[-20000:]))

def click(value):
    return find(re.escape(value), True)

def seek_to_fraction(description, fraction):
    deadline = time.monotonic() + 15
    node = None
    xml = ""
    while time.monotonic() < deadline:
        shell("rm", "-f", "/sdcard/view.xml")
        shell("uiautomator", "dump", "/sdcard/view.xml")
        xml = shell("cat", "/sdcard/view.xml 2>/dev/null || true")
        try:
            root = ET.fromstring(xml)
        except ET.ParseError:
            time.sleep(.5)
            continue
        wait_button = next((item for item in root.iter("node")
                            if item.get("text", "").casefold() in {"wait", "ожидать"}
                            and item.get("enabled") == "true"), None)
        if wait_button is not None:
            left, top, right, bottom = map(int, re.findall(r"\d+", wait_button.get("bounds")))
            shell("input", "tap", str((left + right) // 2), str((top + bottom) // 2))
            time.sleep(2)
            continue
        node = next((item for item in root.iter("node")
                     if item.get("content-desc") == description), None)
        if node is not None:
            break
        time.sleep(.5)
    if node is None:
        with open("preview-seek-failure.xml", "w") as file:
            file.write(xml)
        log = shell("logcat", "-d", "-t", "5000")
        relevant = "\n".join(line for line in log.splitlines()
                              if any(tag in line for tag in
                                     (pkg, "AndroidRuntime", "ActivityManager", "ActivityTaskManager", "SQLite", "Room")))
        raise RuntimeError(("No seek bar", description, xml,
                            shell("dumpsys", "activity", "top")[-1200:], relevant[-20000:]))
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
package = shell("dumpsys", "package", pkg)
assert "versionCode=19 " in package and "versionName=0.1.2-preview.19" in package, package
shell("logcat", "-c")
launch_queue()
find("Прослушано")
find("Открытие сезона")
find("Далее")
find("Сортировка: Сначала длинные")
capture("preview19-queue")
click("Сигнал маяка")
find("Скорость воспроизведения")
persisted = find(r"0:[0-9]{2} / 1:30")
assert abs(time_seconds(persisted) - time_seconds(stamp)) <= 3, (stamp, persisted)
capture("preview19-player")
prefs = shell("run-as", pkg, "cat", "shared_prefs/queue.xml")
assert re.search(r'<boolean name="offline-fixture\.skip" value="true"', prefs), prefs
assert re.search(r'<int name="speed" value="12"', prefs), prefs
assert re.search(r'<string name="offline-fixture">LONGEST</string>', prefs), prefs

click("Слушать")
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
