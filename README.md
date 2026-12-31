# XFiles

Gestionnaire de fichiers Android pensé d'abord pour **TalkBack**, dans l'esprit de l'app Fichiers d'iOS.
Logiciel libre, sans publicité ni pistage.

## Installer

Android 11 minimum. Télécharger la version 1.4.0 :

- [APK pour téléphone récent](https://github.com/THOMASZIMMER13/xfiles/releases/download/v1.4.0/xfiles-1.4.0-arm64.apk) (arm64, 37 Mo) ;
- [APK pour téléphone ancien, en 32 bits](https://github.com/THOMASZIMMER13/xfiles/releases/download/v1.4.0/xfiles-1.4.0-armv7.apk) (armv7, 37 Mo) ;
- [APK pour tous les téléphones](https://github.com/THOMASZIMMER13/xfiles/releases/download/v1.4.0/xfiles-1.4.0.apk), en cas de doute (85 Mo).

Toutes les versions sont dans la [page des versions](https://github.com/THOMASZIMMER13/xfiles/releases).

Ensuite, XFiles propose lui-même les nouvelles versions à l'ouverture. On peut aussi les suivre avec
[Obtainium](https://github.com/ImranR98/Obtainium) en y ajoutant l'adresse de ce dépôt.

Au premier lancement, XFiles demande l'accès à tous les fichiers, indispensable à un gestionnaire de fichiers. Les autres
autorisations sont [expliquées ici](docs/SECURITE.md#autorisations-demandées).

## Accessibilité

- Un fichier est un seul élément, lu dans l'ordre : nom, type, taille, date.
- Toutes les actions sont dans le menu des actions de TalkBack, et dans un menu visible.
- Les annonces sont courtes : un bilan à la fin, rien pendant.
- Le focus revient toujours à un endroit utile.

## Fonctions

- **Fichiers** : copier, déplacer, renommer (aussi par lot), corbeille, favoris, récents, onglets, double panneau.
- **Recherche** par nom, type, date, taille ou texte des documents ; **nettoyage** des gros fichiers et des doublons.
- **Archives** : zip, 7z, tar, RAR et ISO s'ouvrent comme des dossiers ; création en zip, 7z ou tar.gz.
- **Lecteurs** audio, vidéo et documents (texte, PDF, docx, odt, epub) ; éditeur de texte ; informations des MP3.
- **Scanner** guidé à la voix et **reconnaissance de texte**, sur le téléphone.
- **Serveurs** (SMB, SFTP, WebDAV, FTP) et **comptes en ligne** (Google Drive, OneDrive, Dropbox, Box, pCloud, Yandex).
- **Sauvegarde et synchronisation** d'un dossier, à la demande ou planifiées.
- **Accès depuis un ordinateur** du même réseau, dans son navigateur.
- **Coffres chiffrés** et **verrouillage** de l'app par empreinte ou code.
- **Gestion des applications** installées ; dossiers Android/data avec Shizuku (facultatif).

Pour aller plus loin : [fonctions en détail](docs/FONCTIONS.md) et [journal des versions](CHANGELOG.md).

## Sécurité et vie privée

- Aucun compte à créer, aucune donnée envoyée à l'auteur.
- Une fois par jour au plus, XFiles demande à GitHub s'il existe une nouvelle version. Cela se coupe dans Réglages, À propos.
- Les mots de passe des serveurs sont chiffrés et ne quittent pas le téléphone, sauf pour se connecter au serveur.
- Si un fichier synchronisé a changé des deux côtés, les deux versions sont gardées.
- **Limite** : à la synchronisation, deux fichiers de plus de 50 Mo de même nom et de même taille sont tenus pour identiques.
- **Limite** : l'accès depuis un ordinateur n'est pas chiffré. À utiliser chez soi, pas sur un Wi-Fi public.

Le détail est dans [Sécurité et autorisations](docs/SECURITE.md).

## Participer

- [Compiler et publier](docs/COMPILER.md), avec la feuille de route.
- [Règles du dépôt](CLAUDE.md) : accessibilité, sécurité des fichiers, tests.
- Recette sur téléphone : [complète](docs/RECETTE.md) ou [rapide](docs/RECETTE-RAPIDE.md).

## Licence

GPL-3.0, voir [LICENSE](LICENSE).
