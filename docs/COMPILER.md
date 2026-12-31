# Compiler et publier XFiles

Pour les développeurs. Présentation de l'app : [README](../README.md).

## Compiler

Pré-requis :
- JDK 17 ou plus et le SDK Android (compilé avec le SDK 37, cible l'API 36, minimum l'API 30).
- NDK 29.0.14206865 : `sdkmanager "ndk;29.0.14206865"`, ou la variable `ANDROID_NDK_HOME`.
- Go (version indiquée dans `rclone/go.mod`), pour le pont rclone compilé par gomobile.
- cmake et ninja, pour libarchive. Ses sources sont téléchargées et vérifiées par `app/native/build.sh` (étiquette et commit figés).

L'application utilise Android Gradle Plugin 9, Kotlin et Jetpack Compose (Material 3).

```bash
# Tests du pont rclone (avec le détecteur de concurrence)
cd rclone && CGO_ENABLED=1 go test -race ./... && cd ..

# Tests JVM, lint, puis APK
./gradlew testDebugUnitTest lintDebug
./gradlew assembleDebug        # ou assembleRelease
```

Les tâches `buildRclone` et la compilation de libarchive (pour chaque ABI, plus une version pour
la machine utilisée par les tests JVM) sont lancées automatiquement par Gradle.

L'APK debug s'installe à côté de la version release (identifiant `….xfiles.debug`). L'APK release
est optimisé par R8 et décliné par ABI : arm64, armv7, x86_64, plus un APK universel.

Les règles à respecter dans chaque modification (accessibilité, sécurité des fichiers, tests)
sont dans [CLAUDE.md](../CLAUDE.md).

## CI, signature et publication

Le workflow `.github/workflows/build.yml` produit à chaque push un APK debug, et un APK release signé si les secrets
de signature sont présents. Pousser un tag `vX.Y.Z` publie une **GitHub Release** avec l'APK signé ; ses notes sont
reprises de la section `## [X.Y.Z]` du CHANGELOG.

Après chaque construction réussie de `main`, `.github/workflows/apps.yml` installe l'APK release sur un émulateur Android
et y essaie, avec les scripts de `tools/ci/` : l'installation des autres applications, un fichier ouvert depuis une autre
app, la gestion des applications, l'accès depuis un ordinateur et une synchronisation planifiée. Ces essais ne remplacent
pas la recette avec TalkBack.

| Secret | Contenu |
|---|---|
| `XFILES_KEYSTORE_BASE64` | Le fichier `.jks` encodé en base64 |
| `XFILES_KEYSTORE_PASSWORD` | Mot de passe du keystore |
| `XFILES_KEY_ALIAS` | Alias de la clé |
| `XFILES_KEY_PASSWORD` | Mot de passe de la clé |
| `XFILES_GDRIVE_CLIENT_SECRET` | Secret de l'identifiant Google Drive (facultatif ; une variable du même nom reste acceptée) |

Garde-fous de la CI : actions épinglées par SHA de commit, droits en lecture seule sauf pour le job
de publication, clé de signature effacée en fin de job, **lint obligatoire** (une erreur arrête la
construction) et **contrôle des licences** (`./gradlew checkLicenses`, rapport dans
`app/build/reports/licences.txt`) : toute dépendance sous licence incompatible avec la GPL-3.0,
comme la licence UnRAR, fait échouer la construction.

Avant chaque version : [protocole de recette sur téléphone](RECETTE.md), avec TalkBack, et sa [version rapide](RECETTE-RAPIDE.md) (15 minutes).

Après chaque version : mettre à jour le numéro, les liens et les tailles des APK dans la partie « Installer » du README.

**Sauvegardez la clé** : sans elle, les mises à jour ne s'installeront plus par-dessus l'app existante.

## Comptes en ligne (rclone)

Google Drive, OneDrive, Dropbox, Box, pCloud et Yandex Disk passent par [rclone](https://rclone.org/)
(licence MIT), intégré à l'application : le module Go du dossier `rclone/` est compilé en bibliothèque
Android par gomobile (tâche Gradle `buildRclone`, lancée automatiquement). Pré-requis pour compiler :
Go (version indiquée dans `rclone/go.mod`) et le NDK Android (`sdkmanager "ndk;29.0.14206865"`,
ou la variable `ANDROID_NDK_HOME`). Le pont s'inspire de rcbridge de [RSAF](https://github.com/chenxiaolong/RSAF) (GPL-3.0).

La connexion se fait dans le navigateur ; les jetons sont gardés dans la configuration rclone,
chiffrée par un mot de passe lui-même chiffré par le Keystore d'Android.

**Google Drive** : l'identifiant partagé de rclone est retiré par Google en 2026, il faut donc un
identifiant d'application Google de type « Application de bureau » (console Google Cloud, API Google
Drive activée, champ d'application `.../auth/drive`). Celui d'XFiles se règle par les variables du
dépôt `XFILES_GDRIVE_CLIENT_ID` et `XFILES_GDRIVE_CLIENT_SECRET` (`gh variable set …`) ; chacun peut
aussi saisir le sien à l'ajout du compte. Tant que l'application Google n'est pas validée par Google,
elle est limitée à 100 comptes et affiche un avertissement à la connexion.

## Feuille de route

- Format d'archive **WIM** : libarchive ne le lit pas, il faudrait intégrer wimlib (LGPL-3.0) compilée avec le NDK.
- **RAR chiffrés** : libarchive les reconnaît mais ne les déchiffre pas, et le code UnRAR n'est pas compatible avec la GPL.
- Recette sur un téléphone Android 11 ou 12 (FLAG_SECURE, aperçu des applications récentes).
