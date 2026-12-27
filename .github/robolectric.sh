#!/usr/bin/env bash
# Télécharge l'Android simulé des tests (Robolectric, 200 Mo) avant de les lancer. Robolectric ne fait qu'un essai,
# sur Maven Central : un refus passager (« 429 ») faisait échouer tous les tests d'écran. Ici : plusieurs essais, le
# miroir de Google en secours, et l'empreinte vérifiée. Version à suivre si celle de Robolectric change.
set -euo pipefail
version="15-robolectric-12650502-i7"
name="android-all-instrumented-$version"
path="org/robolectric/android-all-instrumented/$version"
dir="$HOME/.m2/repository/$path"
mkdir -p "$dir"

fetch() { # fichier, empreinte SHA-512
  local file="$dir/$1" base
  for attempt in 1 2 3 4; do
    for base in https://repo1.maven.org/maven2 https://maven-central.storage-download.googleapis.com/maven2; do
      if curl -fsSL --max-time 300 -o "$file.part" "$base/$path/$1" && echo "$2  $file.part" | sha512sum -c --status; then
        mv "$file.part" "$file"
        printf '%s' "$2" > "$file.sha512"
        echo "$1 : reçu de $base"
        return 0
      fi
    done
    sleep $((attempt * 10))
  done
  rm -f "$file.part"
  echo "$1 : téléchargement impossible" >&2
  return 1
}

fetch "$name.pom" 2fd37e590a1cc4e661975041a53a307f27e01aa56a4f391325d6644a435d46ce194f1ee9f8acaf8dfd164f8a9fe9b86fe2a0045b515964a3e8d7f02042732c3c
fetch "$name.jar" 87bdd0341838f5f630e1ff412ab29cb2f06e0f8cb7751f14679d11b4ee6084873001f8f6a8581ae6e139fa7c9a654b632412827430f984ebecc3c2588674f7e7
