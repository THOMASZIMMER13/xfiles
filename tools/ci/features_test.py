#!/usr/bin/env python3
"""Nouveautés d'XFiles sur l'émulateur en marche : ce qui dépend vraiment d'Android (services, horaires, réseau).

Usage : features_test.py <APK d'XFiles>
"""

import re
import sys
import tempfile
import time
from pathlib import Path

from device import APP, adb, fail, screen, scroll_to, tap, texts, wait_for
from webdav import serve

ESSAI = "/sdcard/Documents/Essai"


def shell(command):
    return adb("shell", command)


def need(pattern, seconds=30):
    node = wait_for(pattern, seconds)
    if node is None:
        fail(f"Attendu : {pattern}")
    return node


def scroll(pattern):
    node = scroll_to(pattern, 25)
    if node is None:
        fail(f"Introuvable en défilant : {pattern}")
    return node


def explorer():
    """XFiles rouvert, onglet Explorer."""
    adb("shell", "am", "force-stop", APP)
    adb("shell", "am", "start", "-W", "-n", f"{APP}/.MainActivity")
    tap(need("Explorer(, .*)?", 60))
    time.sleep(2)


def eventually(what, check, seconds=60):
    end = time.time() + seconds
    while time.time() < end:
        if check():
            print("OK :", what)
            return
        time.sleep(2)
    fail(what)


def opens_a_file():
    """Un fichier confié par une autre app s'ouvre, et Retour quitte XFiles."""
    shell(f"content call --uri content://media --method scan_file --arg {ESSAI.replace("/sdcard", "/storage/emulated/0")}/a.txt")
    found = shell("content query --uri content://media/external/file --projection _id --where \"_display_name='a.txt'\"")
    number = re.search(r"_id=(\d+)", found)
    if number is None:
        fail(f"a.txt n'est pas dans la médiathèque : {found}")
    print(shell(f"am start -W -a android.intent.action.VIEW -t text/plain -d content://media/external/file/{number.group(1)} -n {APP}/.OpenFileActivity"))
    need("Bonjour depuis une autre app(, .*)?", 60)
    need("Fermer", 5)
    adb("shell", "input", "keyevent", "BACK")
    eventually("Retour quitte XFiles", lambda: "OpenFileActivity" not in shell("dumpsys activity activities | grep -i ResumedActivity"), 20)


def lists_apps():
    explorer()
    tap(scroll("Gestion des applications(, .*)?"))
    need(r"Gestion des applications, \d+ applications?", 60)
    need("XFiles, version .*", 30)
    print("OK : gestion des applications")


def http(address, request, headers=(), body=""):
    """Demande faite depuis l'émulateur : (code, réponse entière). Son réseau n'est pas joignable d'ici, et il n'a pas curl."""
    host, port = address.removeprefix("http://").split(":")
    lines = [f"{request} HTTP/1.1", f"Host: {host}:{port}", "Connection: close", *headers]
    if body:
        lines += ["Content-Type: application/x-www-form-urlencoded", f"Content-Length: {len(body)}"]
    text = "\\r\\n".join(lines) + "\\r\\n\\r\\n" + body
    answer = shell(f"(printf '{text}'; sleep 3) | nc -w 15 {host} {port} 2>&1")
    code = re.match(r"HTTP/1\.1 (\d+)", answer)
    return (code.group(1) if code else "", answer)


def shares_with_a_computer():
    explorer()
    tap(scroll("Accès depuis un ordinateur(, .*)?"))
    tap(need("Démarrer"))
    need("Adresse : .*", 30)
    seen = " ".join(texts(screen()))
    # Lue pour l'oreille : « 192 point 168 point 1 point 36, deux-points, 8080 ».
    address = re.search(r"Adresse : ((?:\d+ point ){3}\d+), deux-points, (\d+)", seen)
    code = re.search(r"Code : ((?:\d ){5}\d)", seen)
    if not address or not code:
        fail(f"Adresse ou code absents : {seen}")
    address = f"http://{address.group(1).replace(' point ', '.')}:{address.group(2)}"
    code = code.group(1).replace(" ", "")
    if "isForeground=true" not in shell(f"dumpsys activity services {APP}/.data.web.WebShareService"):
        fail("Le service de l'accès n'est pas au premier plan")
    first, _ = http(address, "GET /")
    wrong, _ = http(address, "POST /login", body="code=abc")
    right, answer = http(address, "POST /login", body=f"code={code}")
    cookie = re.search(r"(?i)set-cookie: (xfiles=[^;]+)", answer)
    session = [f"Cookie: {cookie.group(1)}"] if cookie else []
    _, page = http(address, "GET /", session)
    print("Réponses :", first, wrong, right)
    if first != "401" or wrong != "401" or right not in ("302", "303") or "Mémoire interne" not in page:
        fail(f"Réponses inattendues ; page : {page[:400]}")
    # Écran éteint, la page répond toujours.
    adb("shell", "input", "keyevent", "SLEEP")
    time.sleep(20)
    _, asleep = http(address, "GET /", session)
    adb("shell", "input", "keyevent", "WAKEUP")
    adb("shell", "wm", "dismiss-keyguard")
    if "Mémoire interne" not in asleep:
        fail("Plus de réponse, écran éteint")
    tap(need("Arrêter l'accès"))
    eventually("l'accès se ferme", lambda: http(address, "GET /")[0] == "", 30)
    print("OK : accès depuis un ordinateur")


def fill(label, text):
    tap(scroll(label))
    time.sleep(1)
    adb("shell", "input", "keyevent", "MOVE_END")
    adb("shell", "input", "keyevent", *["DEL"] * 6)
    adb("shell", "input", "text", text)
    time.sleep(1)
    # Le clavier cache le bas du formulaire, et prendrait le défilement pour de l'écriture.
    if "mInputShown=true" in shell("dumpsys input_method"):
        adb("shell", "input", "keyevent", "BACK")
        time.sleep(1)


def synchronises(folder, log):
    explorer()
    tap(scroll("Ajouter un serveur(, .*)?"))
    tap(need("WebDAV .*"))
    fill("Nom", "Essai-NAS")
    fill("Adresse du serveur", "10.0.2.2")
    fill("Port", "8899")
    tap(scroll("Connexion sécurisée.*"))
    tap(scroll("Enregistrer"))
    time.sleep(3)

    explorer()
    tap(scroll("Sauvegarde et synchronisation(, .*)?"))
    tap(need("Nouvelle tâche"))
    tap(need("Dossier du téléphone, à choisir"))
    for step in ("Mémoire interne", "Documents", "Essai"):
        tap(scroll(step + "(, .*)?"))
        need(step + r", \d+ dossiers?")
    tap(need("Choisir ce dossier"))
    need("Dossier du téléphone, Mémoire interne, Documents, Essai")
    tap(need("Dossier du serveur ou du compte, à choisir"))
    for step in ("Essai-NAS", "Copies"):
        tap(scroll(step + "(, .*)?"))
        need(step + r", \d+ dossiers?")
    tap(need("Choisir ce dossier"))
    tap(scroll("Synchroniser dans les deux sens"))
    tap(scroll("Tous les jours"))
    tap(scroll("Seulement en Wi-Fi"))
    tap(scroll("Enregistrer"))
    need("Essai, synchronisation avec Essai-NAS, tous les jours.*")

    copies = folder / "Copies"
    # XFiles quitté : c'est Android qui lance la tâche, à son heure (avancée ici).
    adb("shell", "input", "keyevent", "HOME")
    print(shell(f"cmd jobscheduler run -f {APP} 7001"))
    eventually("la tâche planifiée envoie les fichiers", lambda: (copies / "sous/b.txt").is_file() and (copies / "a.txt").is_file())
    if (copies / "sous/b.txt").read_text() != "deux":
        fail("Contenu différent sur le serveur")
    time.sleep(5)
    (copies / "a.txt").write_text("changé sur le serveur")
    shell(f"echo -n quatre > {ESSAI}/sous/b.txt")
    print(shell(f"cmd jobscheduler run -f {APP} 7001"))
    eventually("chaque côté reçoit ce qui a changé de l'autre", lambda: shell(f"cat {ESSAI}/a.txt") == "changé sur le serveur" and (copies / "sous/b.txt").read_text() == "quatre")
    left = [p.name for p in copies.rglob(".*")]
    if left:
        fail(f"Fichiers provisoires oubliés : {left}")

    explorer()
    tap(scroll("Sauvegarde et synchronisation(, .*)?"))
    need("Essai, synchronisation avec Essai-NAS, tous les jours, dernier passage aujourd'hui.*", 30)
    if APP in shell("dumpsys notification --noredact | grep NotificationRecord"):
        fail("Un passage réussi ne doit rien notifier")
    print("Demandes au serveur :", len(log))


def main():
    adb("shell", "settings", "put", "global", "hide_error_dialogs", "1")
    time.sleep(20)
    print(adb("install", "-r", sys.argv[1]))
    adb("shell", "pm", "clear", APP)
    adb("shell", "appops", "set", APP, "MANAGE_EXTERNAL_STORAGE", "allow")
    adb("shell", "pm", "grant", APP, "android.permission.POST_NOTIFICATIONS")
    adb("logcat", "-b", "crash", "-c")
    shell(f"mkdir -p {ESSAI}/sous && echo -n 'Bonjour depuis une autre app' > {ESSAI}/a.txt && echo -n deux > {ESSAI}/sous/b.txt")

    opens_a_file()
    lists_apps()
    shares_with_a_computer()
    with tempfile.TemporaryDirectory() as folder:
        folder = Path(folder)
        (folder / "Copies").mkdir()
        synchronises(folder, serve(folder, 8899))
    crashes = adb("logcat", "-b", "crash", "-d")
    if APP in crashes:
        fail(crashes)
    print("Tout est bon.")


main()
