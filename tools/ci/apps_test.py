#!/usr/bin/env python3
"""Mes autres applications, vraiment installées sur l'émulateur en marche depuis les boutons de « À propos ».

Usage : apps_test.py <APK d'XFiles>
"""

import sys
import time

from device import APP, adb, fail, installed, screen, scroll_to, tap, texts, wait_for

APPS = {
    "IndexNotes": "fr.tzimmer.indexnotes",
    "Lisio": "org.grakovne.lissen.access.preview",
    "JellyAccess": "com.tzimmer.jellyaccess",
}


def open_settings():
    adb("shell", "am", "start", "-W", "-n", f"{APP}/.MainActivity")
    settings = wait_for("Réglages", 60)
    if settings is None:
        fail("Le bouton « Réglages » n'est pas à l'écran")
    tap(settings)


def main():
    # Une application de l'émulateur qui ne répond plus pose une fenêtre par-dessus tout.
    adb("shell", "settings", "put", "global", "hide_error_dialogs", "1")
    time.sleep(20)
    print(adb("install", "-r", sys.argv[1]))
    print("XFiles", installed())
    adb("shell", "appops", "set", APP, "MANAGE_EXTERNAL_STORAGE", "allow")
    adb("shell", "appops", "set", APP, "REQUEST_INSTALL_PACKAGES", "allow")

    for name, package in APPS.items():
        adb("uninstall", package)
        # Reparti de zéro à chaque fois : la fenêtre d'Android peut rester devant après une installation.
        adb("shell", "am", "force-stop", APP)
        open_settings()
        button = scroll_to(f"Installer, {name}")
        if button is None:
            fail(f"{name} n'est pas proposée")
        tap(button)
        if wait_for(f"Installer {name} \\?", 60) is None:
            fail(f"Rien n'est demandé avant de télécharger {name}")
        print("Question :", [t for t in texts(screen()) if t.startswith("Téléchargement")])
        if installed(package) is not None:
            fail(f"{name} est installée sans accord")
        tap(wait_for("Installer", 10))
        # Fenêtre d'Android, dans la langue de l'émulateur ; « Installer » d'XFiles ne correspond pas.
        confirm = wait_for("(?i)install|update", 300)
        if confirm is None:
            fail(f"Android n'a rien demandé pour {name}")
        print("Android :", texts(screen()))
        tap(confirm)
        end = time.time() + 180
        while installed(package) is None and time.time() < end:
            time.sleep(3)
        if installed(package) is None:
            fail(f"{name} n'est pas installée")
        print(f"{name} installée :", installed(package))
        adb("shell", "am", "start", "-W", "-n", f"{APP}/.MainActivity")
        opener = scroll_to(f"Ouvrir, {name}", 5)
        if opener is None:
            fail(f"{name} n'est pas montrée comme installée")
        tap(opener)
        time.sleep(8)
        if package not in adb("shell", "dumpsys", "activity", "activities").split("mResumedActivity")[-1][:400] and \
                package not in adb("shell", "dumpsys", "window").split("mCurrentFocus")[-1][:300]:
            fail(f"« Ouvrir, {name} » n'ouvre pas l'application")
        print(f"{name} s'ouvre depuis XFiles")


main()
