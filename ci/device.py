"""Drive the installed app from outside its process, including the system installer."""
import atexit
import re
import subprocess as sp
import sys
import time
import xml.etree.ElementTree as ET

pkg = "top.polonair.walteryt"
mode = sys.argv[1]
last_point = None

def shell(*args):
    return sp.check_output(["adb", "shell", *args], text=True, timeout=30).strip()

def display_size():
    return tuple(map(int, re.findall(r"(\d+)x(\d+)", shell("wm", "size"))[-1]))

def on_screen(node, width, height):
    try:
        left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds", "")))
    except ValueError:
        return False
    center_x, center_y = (left + right) // 2, (top + bottom) // 2
    return right > left and bottom > top and 0 <= center_x < width and 0 <= center_y < height

def launch(open_queue=False):
    shell("am", "start", "-W", "-n", pkg + "/.MainActivity")
    if open_queue:
        scroll_to("Открыть очередь", tap=True)

def capture(name):
    with open(name + ".png", "wb") as file:
        sp.run(["adb", "exec-out", "screencap", "-p"], stdout=file, check=True)

def visible(pattern):
    shell("rm", "-f", "/sdcard/view.xml")
    shell("uiautomator", "dump", "/sdcard/view.xml")
    try:
        root = ET.fromstring(shell("cat", "/sdcard/view.xml 2>/dev/null || true"))
    except ET.ParseError:
        return None
    width, height = display_size()
    nodes = list(reversed(list(root.iter("node"))))
    wait_button = next((node for node in nodes
                        if node.get("text", "").casefold() in {"wait", "ожидать"}
                        and node.get("enabled") == "true" and on_screen(node, width, height)), None)
    if wait_button is not None:
        x, y, a, b = map(int, re.findall(r"\d+", wait_button.get("bounds")))
        shell("input", "tap", str((x+a)//2), str((y+b)//2))
        time.sleep(2)
        return None
    for node in nodes:
        if not on_screen(node, width, height):
            continue
        for value in (node.get("text", ""), node.get("content-desc", "")):
            if value and re.fullmatch(pattern, value, re.I) and node.get("enabled") == "true":
                return node
    return None

def scroll_to(pattern, tap=False):
    width, height = map(int, re.findall(r"(\d+)x(\d+)", shell("wm", "size"))[-1])
    center = str(width // 2)
    for start, end in ((height * 3 // 4, height // 4), (height // 4, height * 3 // 4)):
        for _ in range(20):
            node = visible(pattern)
            if node is not None:
                if tap:
                    x, y, a, b = map(int, re.findall(r"\d+", node.get("bounds")))
                    point = (str((x+a)//2), str((y+b)//2))
                    shell("input", "tap", *point)
                    return point
                return node.get("text") or node.get("content-desc")
            shell("input", "swipe", center, str(start), center, str(end), "250")
            time.sleep(.2)
    raise RuntimeError(("Could not scroll to", pattern))

def open_queue_after_launch():
    if visible("Очередь") is None:
        shell("uiautomator", "dump", "/sdcard/view.xml")
        xml = shell("cat", "/sdcard/view.xml 2>/dev/null || true")
        with open("ui-open-queue-failure.xml", "w") as file:
            file.write(xml)
        log = shell("logcat", "-d", "-t", "5000")
        with open("ui-open-queue-failure.txt", "w") as file:
            file.write(shell("dumpsys", "activity", "top") + "\n" + log)
        capture("ui-open-queue-failure")
        scroll_to("Открыть очередь", tap=True)

def assert_disabled_actions(*descriptions):
    symbols = {"Нравится": "♡", "Описание выпуска": "▤", "Комментарии": "▱"}
    missing = {}
    xml = ""
    for _ in range(8):
        shell("rm", "-f", "/sdcard/view.xml")
        shell("uiautomator", "dump", "/sdcard/view.xml")
        xml = shell("cat", "/sdcard/view.xml 2>/dev/null || true")
        try:
            root = ET.fromstring(xml)
        except ET.ParseError:
            time.sleep(.25)
            continue
        nodes = list(root.iter("node"))
        wait_button = next((node for node in nodes
                            if node.get("text", "").casefold() in {"wait", "ожидать"}
                            and node.get("enabled") == "true"), None)
        if wait_button is not None:
            x, y, a, b = map(int, re.findall(r"\d+", wait_button.get("bounds")))
            shell("input", "tap", str((x + a) // 2), str((y + b) // 2))
            time.sleep(2)
            continue
        missing = {}
        for description in descriptions:
            matches = [item.attrib for item in nodes if item.get("content-desc") == description or
                       item.get("text") == symbols.get(description)]
            if not any(item.get("enabled") == "false" for item in matches):
                missing[description] = matches
        if not missing:
            return
        time.sleep(.25)
    with open("ui-disabled-actions.xml", "w") as file:
        file.write(xml)
    raise AssertionError(missing)

def visible_bounds(pattern):
    shell("rm", "-f", "/sdcard/view.xml")
    shell("uiautomator", "dump", "/sdcard/view.xml")
    root = ET.fromstring(shell("cat", "/sdcard/view.xml 2>/dev/null || true"))
    width, height = display_size()
    for node in reversed(list(root.iter("node"))):
        value = node.get("text", "")
        if value and re.fullmatch(pattern, value, re.I) and node.get("enabled") == "true" and on_screen(node, width, height):
            return tuple(map(int, re.findall(r"\d+", node.get("bounds"))))
    raise RuntimeError(("No visible bounds for", pattern))

def find(pattern, tap=False, timeout=45):
    global last_point
    end = time.monotonic() + timeout
    labels = []
    while time.monotonic() < end:
        time.sleep(.6)
        shell("rm", "-f", "/sdcard/view.xml")
        shell("uiautomator", "dump", "/sdcard/view.xml")
        try:
            root = ET.fromstring(shell("cat /sdcard/view.xml 2>/dev/null || true"))
        except ET.ParseError:
            continue
        labels = []
        width, height = display_size()
        nodes = list(reversed(list(root.iter("node"))))
        wait_button = next((node for node in nodes
                            if node.get("text", "").casefold() in {"wait", "ожидать"}
                            and node.get("enabled") == "true" and on_screen(node, width, height)), None)
        if wait_button is not None:
            x, y, a, b = map(int, re.findall(r"\d+", wait_button.get("bounds")))
            shell("input", "tap", str((x+a)//2), str((y+b)//2))
            time.sleep(2)
            continue
        for node in nodes:
            if not on_screen(node, width, height):
                continue
            candidates = [node.get("text", ""), node.get("content-desc", "")]
            labels.extend(value for value in candidates if value)
            match = next((value for value in candidates if value and re.fullmatch(pattern, value, re.I)), None)
            if match is not None and node.get("enabled") == "true":
                print("Found", match, flush=True)
                x, y, a, b = map(int, re.findall(r"\d+", node.get("bounds")))
                last_point = (str((x+a)//2), str((y+b)//2))
                if tap:
                    print("Tapping", last_point, node.get("class"), node.get("resource-id"), flush=True)
                    shell("input", "tap", *last_point)
                    return last_point
                return match
    with open("ui-failure.xml", "w") as file:
        file.write(shell("cat", "/sdcard/view.xml", "2>/dev/null || true"))
    capture("ui-failure")
    log = shell("logcat", "-d", "-t", "500")
    relevant = "\n".join(line for line in log.splitlines()
                          if pkg in line or "AndroidRuntime" in line or "ActivityManager" in line)
    raise RuntimeError((pattern, labels, shell("dumpsys", "activity", "top")[-1000:], relevant[-5000:]))

def click(text):
    return find(text, True)

def tap_last():
    if last_point is None:
        raise RuntimeError("No previously found UI point")
    shell("input", "tap", *last_point)

def pause_media():
    for _ in range(12):
        shell("input", "keyevent", "KEYCODE_MEDIA_PAUSE")
        time.sleep(.5)
        dump = shell("dumpsys", "media_session")
        if re.search(r"state=PlaybackState \{state=(?:\w+\()?2\b", dump):
            return
    raise RuntimeError(dump[-2000:])

if mode == "media":
    shell("cmd", "connectivity", "airplane-mode", "enable")
    assert shell("settings", "get", "global", "airplane_mode_on") == "1"
    with open("ci/test-cover.png", "rb") as file:
        cover = file.read()
    sp.run(["adb", "shell", "run-as", pkg, "mkdir", "-p", "cache/episode-artwork"], check=True)
    sp.run(["adb", "shell", "run-as", pkg, "tee", "cache/episode-artwork/0123456789a.jpg"],
           input=cover, stdout=sp.DEVNULL, check=True)

launch()
if mode == "media":
    click("Открыть очередь")
    find("Доступно офлайн .*")
    capture("ui-queue")
    scroll_to("Ночная смена")
    for _ in range(20):
        artwork_log = shell("logcat", "-d", "-s", "WalterArtwork:D")
        if "Disk cache hit 0123456789a" in artwork_log and "Unavailable night000001" in artwork_log:
            break
        time.sleep(.5)
    assert "Disk cache hit 0123456789a" in artwork_log, artwork_log[-2000:]
    assert "Unavailable night000001" in artwork_log, artwork_log[-2000:]
    width, height = display_size()
    for _ in range(8):
        if visible("Прослушано") is not None and visible("Далее") is not None:
            break
        shell("input", "swipe", str(width // 2), str(height // 4), str(width // 2), str(height * 3 // 4), "250")
    click("Сейчас воспроизводится")
    find("Скорость воспроизведения")
    capture("ui-player")
    assert_disabled_actions("Нравится", "Описание выпуска", "Комментарии")
    click("1×")
    time.sleep(.5)
    with open("media-speed.png", "wb") as file:
        sp.run(["adb", "exec-out", "screencap", "-p"], stdout=file, check=True)
    click("1,2×")
    click(r"\+0\.1")
    click("Готово")
    find("1,3×")
    click("Таймер сна")
    click("До конца выпуска")
    click("Таймер сна")
    click("Выключить")
    click("Следующий выпуск")
    pause_media()
    find("Как устроена память")
    click("Предыдущий выпуск")
    pause_media()
    find("Открытие сезона")
    click("Очередь")
    find("Далее")
    click("Настройки")
    click("Настройки воспроизведения")
    click("Гарнитура · перемотка")
    click("Настройки воспроизведения")
    click("Гарнитура · выпуски")
    click("Открыть очередь")
    scroll_to("Сигнал маяка", tap=True)
    pause_media()
    find("1,3×")
    shell("am", "force-stop", pkg)
    shell("wm", "size", "560x1280")
    shell("settings", "put", "system", "font_scale", "1.25")
    launch(open_queue=True)
    open_queue_after_launch()
    find("Доступно офлайн .*")
    capture("ui-queue-large-text")
    click("Сигнал маяка")
    find("Скорость воспроизведения")
    capture("ui-player-large-text")
    shell("am", "force-stop", pkg)
    shell("settings", "put", "system", "font_scale", "1.0")
    shell("wm", "size", "reset")
    launch(open_queue=True)
    open_queue_after_launch()
    find("1,3×")
    click("Слушать")
    time.sleep(3)
    shell("input", "keyevent", "KEYCODE_HOME")
    shell("cmd", "statusbar", "expand-settings")
    time.sleep(2)

    def capture(name):
        with open("media-" + name + ".png", "wb") as file:
            sp.run(["adb", "exec-out", "screencap", "-p"], stdout=file, check=True)

    def playback_state(state):
        for _ in range(15):
            dump = shell("dumpsys", "media_session")
            if pkg in dump and re.search(r"state=PlaybackState \{state=(?:\w+\()?"+str(state)+r"\b", dump):
                return
            time.sleep(.5)
        raise RuntimeError(dump[-4000:])

    capture("shade")
    notice = shell("dumpsys", "notification", "--noredact")
    with open("media-notification.txt", "w") as file:
        file.write(notice)
    with open("media-session.txt", "w") as file:
        file.write(shell("dumpsys", "media_session"))
    assert any(pkg in record and "android.mediaSession" in record and "Сигнал маяка" in record
               for record in notice.split("NotificationRecord(")), "Missing session notification"
    playback_state(3)
    assert "speed=1.3," in shell("dumpsys", "media_session")
    shell("input", "keyevent", "KEYCODE_MEDIA_PAUSE")
    time.sleep(1)
    capture("paused")
    playback_state(2)
    shell("input", "keyevent", "KEYCODE_MEDIA_PLAY")
    playback_state(3)
    shell("cmd", "statusbar", "collapse")
    shell("locksettings", "set-disabled", "false")
    shell("input", "keyevent", "KEYCODE_SLEEP")
    time.sleep(2)
    shell("input", "keyevent", "KEYCODE_WAKEUP")
    time.sleep(2)
    capture("lock")
    playback_state(3)
    shell("wm", "dismiss-keyguard")
    shell("input", "keyevent", "KEYCODE_MEDIA_PAUSE")
    playback_state(2)
    launch()
    # Android can restore the queue directly when bringing its task forward.
    if find("Открыть очередь|Слушать") == "Открыть очередь":
        click("Открыть очередь")
    find("Слушать")
    scroll_to("Ночная смена", tap=True)
    time.sleep(2)
    playback_state(3)
    dump = shell("dumpsys", "media_session")
    assert "speed=1.3," in dump and "Ночная смена" in dump, dump[-4000:]
    print("System controls and 1.3x playback after restart and episode change verified")
    sys.exit(0)
find("Версия 0.1.0 · Сборка 1")
first = find("Первый запуск: .*")
shell("am", "force-stop", pkg)
launch()
assert find("Первый запуск: .*") == first
if mode == "baseline":
    sp.run(["adb", "install", "-r", "B.apk"], check=True)
    launch()
    find("Версия 0.1.1 · Сборка 2")
    assert find("Первый запуск: .*") == first
    click("Открыть очередь")
    find("Сигнал маяка")
    print("Bootstrap -> offline player verified")
    sys.exit(0)
if mode == "debug":
    click("Открыть очередь")
    find("Доступно офлайн .*")
    capture("ui-queue")
    scroll_to("Действия: Как устроена память", tap=True)
    find("Переместить в историю")
    shell("input", "keyevent", "KEYCODE_BACK")
    scroll_to("Длинный разговор.*")
    before_player = visible_bounds("Длинный разговор.*")
    capture("ui-queue-long-title")
    click("Сигнал маяка")
    find("Скорость воспроизведения")
    assert_disabled_actions("Нравится", "Описание выпуска", "Комментарии")
    capture("ui-player")
    click("Очередь")
    find("Длинный разговор.*")
    after_player = visible_bounds("Длинный разговор.*")
    assert before_player == after_player, (before_player, after_player)
    scroll_to("Длинный разговор.*", tap=True)
    pause_media()
    scroll_to("Длинный разговор.*", tap=True)
    find("Скорость воспроизведения")
    capture("ui-player-long-title")
    click("Очередь")
    scroll_to("Сигнал маяка", tap=True)
    pause_media()
    scroll_to("Сигнал маяка", tap=True)
    find("Скорость воспроизведения")
    shell("wm", "size", "560x1280")
    shell("settings", "put", "system", "font_scale", "1.25")
    shell("am", "force-stop", pkg)
    launch()
    scroll_to("Открыть очередь", tap=True)
    find("Доступно офлайн .*")
    capture("ui-queue-large-text")
    scroll_to("Длинный разговор.*")
    capture("ui-queue-large-text-long")
    scroll_to("Длинный разговор.*", tap=True)
    pause_media()
    scroll_to("Длинный разговор.*", tap=True)
    find("Скорость воспроизведения")
    capture("ui-player-large-text")
    shell("am", "force-stop", pkg)
    shell("settings", "put", "system", "font_scale", "1.0")
    shell("wm", "size", "reset")
    launch()
    shell("cmd", "connectivity", "airplane-mode", "enable")
    try:
        assert shell("settings", "get", "global", "airplane_mode_on") == "1"
        click("Открыть очередь")
        scroll_to("Сигнал маяка", tap=True)
        pause_media()
        scroll_to("Сигнал маяка", tap=True)
        toggle = click("Слушать")
        time.sleep(1)
        shell("input", "keyevent", "KEYCODE_SLEEP")
        time.sleep(5)
        shell("input", "keyevent", "KEYCODE_WAKEUP")
        shell("wm", "dismiss-keyguard")
        time.sleep(1)
        # The clock changes continuously, so dump the UI only after pausing.
        shell("input", "tap", *toggle)
        find("Слушать")
        stamp = find(r"0:[0-9]{2} / 1:30")
        assert int(stamp[2:4]) >= 4, stamp
        shell("am", "force-stop", pkg)
        launch()
        click("Открыть очередь")
        find(re.escape(stamp))
        toggle = click("Слушать")
        time.sleep(3)
        # The clock changes continuously, so dump the UI only after pausing.
        shell("input", "tap", *toggle)
        find("Слушать")
        assert find(r"0:[0-9]{2} / 1:30") > stamp
        click("Сигнал маяка")
        click("Вперёд на 30 с")
        find(r"0:[34][0-9] / 1:30")
        click("Назад на 15 с")
        find(r"0:[12][0-9] / 1:30")
        click("Таймер сна")
        click("До конца выпуска")
        click("Таймер сна")
        click("Выключить")
        click("1×")
        click("1,2×")
        click("Готово")
        find("1,2×")
        shell("input", "keyevent", "KEYCODE_SLEEP")
        shell("input", "keyevent", "KEYCODE_MEDIA_NEXT")
        time.sleep(1)
        shell("input", "keyevent", "KEYCODE_WAKEUP")
        shell("wm", "dismiss-keyguard")
        find(r"0:[56][0-9] / 1:30")
        click("Очередь")
        click("Настройки")
        click("Настройки воспроизведения")
        click("Гарнитура · перемотка")
        click("Открыть очередь")
        shell("input", "keyevent", "KEYCODE_SLEEP")
        shell("input", "keyevent", "KEYCODE_MEDIA_NEXT")
        time.sleep(3)
        shell("input", "keyevent", "KEYCODE_MEDIA_PAUSE")
        shell("input", "keyevent", "KEYCODE_WAKEUP")
        shell("wm", "dismiss-keyguard")
        launch()
        screen = find("Открыть очередь|Очередь")
        if screen == "Открыть очередь":
            click("Открыть очередь")
        # Media-next selected and paused this short episode above; choose a different
        # ready episode here to verify that manual selection starts playback.
        scroll_to("Радионочь", tap=True)
        pause_media()
        click("Очередь")
        click("Настройки")
        click("Настройки воспроизведения")
        click("Гарнитура · выпуски")
        click("Открыть очередь")
        click("Сортировка: Сначала короткие")
        find("Сначала короткие")
        shell("input", "keyevent", "KEYCODE_BACK")
        find("Сортировка: Сначала короткие")
        click("Сортировка: Сначала короткие")
        click("Сначала длинные")
        find("Сортировка: Сначала длинные")
        scroll_to("Открытие сезона")
        find("Открытие сезона")
        shell("am", "force-stop", pkg)
        launch()
        if find("Открыть очередь|Очередь") == "Открыть очередь":
            click("Открыть очередь")
        find("Сортировка: Сначала длинные")
    finally:
        shell("cmd", "connectivity", "airplane-mode", "disable")
if mode == "first":
    sys.exit(0)
if mode == "debug":
    click("Настройки")
    click("Хранение и сеть")
    click("Сеть · только Wi-Fi")
    click("Только вручную")
    click("Открыть очередь")
    audio = sp.Popen([sys.executable, "ci/audio_server.py"])
    atexit.register(audio.terminate)
    find("Сортировка: Сначала длинные")
    scroll_to("Тест загрузки", tap=True)
    time.sleep(8)
    part = "files/audio/offline-fixture/episode-4.audio"
    print(shell("run-as", pkg, "ls", "-l", part + ".part"), flush=True)
    shell("input", "keyevent", "KEYCODE_MEDIA_PAUSE")
    find("Слушать")
    streamed = find(r"0:[0-9]{2} / 1:30")
    assert 1 <= int(streamed[2:4]) <= 14, streamed
    for _ in range(35):
        if shell("run-as", pkg, "sh", "-c", f"'test -f {part} && echo done || echo wait'") == "done":
            break
        time.sleep(1)
    else:
        raise RuntimeError("Audio was not committed")
    audio.terminate()
    click("Настройки")
    click("Проверить обновления")
    find("Не удалось получить обновление.*")
    server = sp.Popen([sys.executable, "-m", "http.server", "8765", "--directory", "site"])
    atexit.register(server.terminate)
    time.sleep(1)
click("Проверить обновления")
find("Доступна версия 0.1.1", timeout=90)
click("Скачать обновление")
find("Установить обновление", True, 120)
find("Allow from this source|Разрешить установку из этого источника")
shell("input", "keyevent", "BACK")
shell("appops", "set", pkg, "REQUEST_INSTALL_PACKAGES", "allow")
click("Установить обновление")
click("Cancel|Отмена")
click("Установить обновление")
click("Update|Install|Обновить|Установить")
for _ in range(60):
    if "versionCode=2 " in shell("dumpsys", "package", pkg):
        break
    time.sleep(1)
else:
    raise RuntimeError("Package was not updated")
click("Open|Открыть")
find("Версия 0.1.1 · Сборка 2")
assert find("Первый запуск: .*") == first
click("Проверить обновления")
find("Нет доступных обновлений")
if mode == "debug":
    shell("am", "force-stop", pkg)
    shell("am", "start", "-W", "-n", pkg + "/.MainActivity", "--ez", "show_settings", "true",
          "--ez", "ci_account_panel", "true")
    find("Выйти из YouTube")
    click("Выйти из YouTube")
    find("Войти в YouTube")
    session_prefs = shell("run-as", pkg, "cat", "shared_prefs/youtube.xml")
    assert 'name="session"' not in session_prefs and 'name="channel"' not in session_prefs, session_prefs
    click("Проверить обновления")
    find("Нет доступных обновлений")
    shell("am", "force-stop", pkg)
    launch()
    find("Открыть очередь")
if mode == "debug":
    click("Открыть очередь")
    find(re.escape(streamed))
    find("Сортировка: Сначала длинные")
    scroll_to("Как устроена память")
    capture("ui-queue-last")
    find("Слушать")
    click("Слушать")
    find("Пауза")
    tap_last()
    find("Слушать")
    assert shell("run-as", pkg, "test", "-f", part) == "", "Downloaded fixture was not preserved by update"
    find("1,2×")
    print(shell("run-as", pkg, "ls", "-l", part), flush=True)
print("A -> B verified, first launch preserved")
if mode == "debug":
    server.terminate()
