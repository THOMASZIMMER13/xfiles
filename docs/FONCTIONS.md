# Fonctions en détail

La présentation courte est dans le [README](../README.md).

## Principes d'accessibilité

- Chaque fichier ou dossier est **un seul élément TalkBack**, lu dans l'ordre : nom, type, taille, date.
- Toutes les actions sont des **actions personnalisées TalkBack** (balayer vers le haut puis vers le bas, ou le menu des actions).
- Les annonces sont **courtes et jamais répétées** : un bilan à la fin d'une opération, pas de bavardage pendant.
- Les titres sont marqués comme **titres**, l'ordre de balayage est logique, rien de décoratif ne prend le focus.
- **Tout est possible sans voir l'écran**, y compris la sélection multiple, les conflits de nom et la corbeille.
- Le focus est toujours replacé à un endroit utile : élément d'où l'on revient, élément créé, voisin d'un élément supprimé.

## Fonctions

- Onglets **Récents**, **Favoris**, **Explorer** ; mémoire interne, carte SD, clé USB (annoncées au branchement et au retrait), catégories (Images, Vidéos, Audio, Documents, Archives, APK).
- Créer, renommer (aussi **par lot**), copier, déplacer, dupliquer, partager, compresser ; **sélection multiple**.
- **Corbeille** par volume avec restauration, purge après 30 jours.
- **Recherche** par nom (sans tenir compte des majuscules ni des accents, avec * et ?), type, date, taille, et dans le texte des documents ; **nettoyage** (gros fichiers, doublons, anciens téléchargements).
- **Archives** : parcourir, ouvrir, extraire, comme des dossiers. Formats lus :
  - zip, 7z, tar, gz, bz2 et xz ;
  - **RAR 4 et RAR 5**, images **ISO**, par libarchive (licence BSD) compilée avec le NDK ; les RAR chiffrés sont reconnus mais pas extraits.

  Création en zip (AES-256 facultatif), 7z ou tar.gz. Garde-fou contre les archives piégées : ratio, taille et chemins hors du dossier refusés.
- Opérations longues en **arrière-plan** avec notification et annulation. L'avancement est lu par paliers de 10 %. L'espace libre et la limite de 4 Go du FAT32 sont vérifiés avant de commencer.
  Une opération demandée pendant une autre attend son tour dans une **file**.
- **Sauvegarde et synchronisation** d'un dossier avec un serveur ou un compte, à la demande ou planifiées. Si un fichier a changé des deux côtés, les deux versions sont gardées.
- **Accès depuis un ordinateur** du même réseau, par une page web accessible protégée par un code.
- **Gestion des applications** : ouvrir, enregistrer ou partager l'APK, désinstaller ; installation des APK et des « .apks ».
- **Ouvrir avec XFiles** depuis une autre app ; **informations des MP3** ; tri propre à un dossier.
- **Onglets** et **double panneau** (facultatifs), copie directe d'un panneau à l'autre.
- **Lecteur audio et vidéo** (FFmpeg, sous-titres, audiodescription) et **lecteur de documents** (txt, PDF, docx, odt, epub), un paragraphe par arrêt TalkBack ; éditeur de texte.
- **Reconnaissance de texte** (PaddleOCR, sur le téléphone) et **scanner de documents** guidé à la voix.
- **Serveurs** :
  - SMB 2/3 (signature, et chiffrement si le serveur le propose) ;
  - SFTP, par mot de passe ou clé privée, avec l'empreinte du serveur vérifiée ;
  - WebDAV, avec HTTP en clair limité au réseau local ;
  - FTP et FTPS ;
  - tri, recherche, favoris, copie d'un serveur à l'autre.
- **Comptes en ligne** : Drive, OneDrive, Dropbox, Box, pCloud, Yandex, par rclone (connexion dans le navigateur).
- **Coffres chiffrés**, compatibles avec rclone crypt.
- **Mises à jour** depuis l'app, et installation de mes autres applications accessibles : IndexNotes, Lisio et JellyAccess (Réglages, À propos).
- **Verrouillage** par empreinte ou code ; dossiers **Android/data**, obb et media avec Shizuku (facultatif).

Détail par version : [journal des versions](../CHANGELOG.md).
