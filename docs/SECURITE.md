# Sécurité et autorisations

Le résumé est dans le [README](../README.md).

## Autorisations demandées

- **Accès à tous les fichiers** : indispensable à un gestionnaire de fichiers. Demandée au premier lancement.
- **Notifications** : progression des opérations longues, panne d'une sauvegarde planifiée. Demandée au premier besoin, facultative.
- **Appareil photo** : scanner de documents. Demandée à l'ouverture du scanner, facultative.
- **Installer des applications** : APK, mises à jour. Android demande l'accord.
- **Désinstaller des applications** : gestion des applications. Android demande confirmation à chaque fois.
- **Liste des applications installées** : gestion des applications. Accordée à l'installation ; la liste ne quitte pas le téléphone.
- **Internet et état du réseau** : serveurs, comptes, accès depuis un ordinateur, mises à jour. Accordée à l'installation.
- **Démarrage avec le téléphone** : garder l'horaire des sauvegardes planifiées. Accordée à l'installation.

## Protections et limites

- **Mots de passe des serveurs** : chiffrés (AES-256-GCM) par une clé du Keystore d'Android, qui ne quitte pas le téléphone.
- **Comptes en ligne** : XFiles ne voit jamais le mot de passe du compte, seulement un jeton révocable ; la configuration rclone qui le contient est chiffrée.
- **Coffres** : rclone crypt (contenus et noms) ; le mot de passe n'est enregistré que scellé par l'empreinte, si on le demande.
- **Aucune sauvegarde** des données de l'app (sauvegarde Google et transfert d'appareil désactivés).
- **Shizuku** : facultatif ; il ne sert qu'à lire et écrire dans Android/data, obb et media, sans jamais supprimer ces racines.
- **Fichiers** :
  - les suppressions et les parcours ne suivent jamais les liens symboliques ;
  - les noms venus d'un serveur ou d'une archive ne peuvent pas sortir du dossier de destination ;
  - les raccourcis venus d'autres apps n'ouvrent qu'un dossier du stockage partagé.
- **Coffres** : à la fermeture, effacement des copies déchiffrées, du texte reconnu, des aperçus, des récents et des positions de lecture.
- **Média d'un coffre** : écran verrouillé et notification affichent « Fichier du coffre ».
- **Applications récentes** : aperçu masqué quand l'app est verrouillée ou qu'un coffre est ouvert.
- **Mes autres applications** (Réglages, À propos) : IndexNotes, Lisio et JellyAccess ; taille, paquet et signature
  vérifiés avant l'installeur d'Android ; aucune demande au réseau avant « Installer ».
- **Mises à jour** : recherche sur les versions publiées de ce dépôt, à la demande, et une fois par jour au plus à
  l'ouverture (option activée au départ) ; rien n'est téléchargé sans l'accord de l'utilisateur ; empreinte, signature et numéro vérifiés avant l'installeur d'Android.
- **Accès depuis un ordinateur** : fermé au départ ; seulement sur l'adresse du réseau local, avec un code neuf à chaque
  démarrage (cinq erreurs bloquent une minute) ; s'arrête après 30 minutes sans visite ou si le réseau change ; un fichier
  n'est jamais remplacé, et une suppression va dans la corbeille. La liaison **n'est pas chiffrée** : à n'utiliser que
  sur un réseau de confiance.
- **Synchronisation** : un envoi n'apparaît sous son nom qu'une fois complet ; un dossier illisible ou absent n'est jamais pris
  pour un dossier vide ; ni les coffres, ni les fichiers cachés, ni les liens symboliques n'en font partie. Limite : un
  fichier de plus de 50 Mo déjà présent des deux côtés, ou changé des deux côtés, avec la même taille mais des dates
  différentes, est tenu pour identique sans que son contenu soit comparé.
- **Fichiers confiés par une autre app** : ouverts sur place s'ils sont dans le stockage partagé, sinon dans une copie privée effacée ensuite.
- **Réseau** : HTTP en clair seulement vers le réseau local ; analyse WebDAV protégée contre XXE.
