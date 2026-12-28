"""Écran de l'émulateur en marche, lu et touché comme le ferait un utilisateur."""

import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

APP = "io.github.thomaszimmer13.xfiles"


def adb(*args):
    """Ce qu'affiche la commande ; rien si l'émulateur, trop lent, ne répond pas."""
    try:
        return subprocess.run(["adb", *args], capture_output=True, text=True, timeout=180).stdout
    except subprocess.TimeoutExpired:
        print("Pas de réponse :", *args[:4])
        return ""


def installed(package=APP):
    found = re.search(r"versionName=(.+)", adb("shell", "dumpsys", "package", package))
    return found.group(1).strip() if found else None


def screen():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    try:
        return ET.fromstring(adb("exec-out", "cat", "/sdcard/ui.xml"))
    except ET.ParseError:
        return ET.Element("hierarchy")


def texts(root):
    return [t for n in root.iter("node") for t in (n.get("text"), n.get("content-desc")) if t]


def wait_for(pattern, seconds, quiet=False):
    """Élément dont le texte entier correspond, attendu [seconds] secondes."""
    end = time.time() + seconds
    root = ET.Element("hierarchy")
    while time.time() < end:
        root = screen()
        for node in root.iter("node"):
            if any(re.fullmatch(pattern, node.get(a) or "") for a in ("text", "content-desc")):
                return node
        time.sleep(1)
    if not quiet:
        print(f"Introuvable : {pattern}\nÀ l'écran : {texts(root)}")
    return None


def tap(node):
    left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
    adb("shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2))


def scroll_to(pattern, swipes=40):
    """Élément cherché de plus en plus bas."""
    for _ in range(swipes):
        node = wait_for(pattern, 2, quiet=True)
        if node is not None:
            return node
        adb("shell", "input", "swipe", "540", "1700", "540", "1100", "600")
    return wait_for(pattern, 3)


def fail(why):
    print("ÉCHEC :", why)
    print(adb("logcat", "-d", "-t", "200"))
    sys.exit(1)
