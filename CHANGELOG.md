# Journal des versions

Les versions suivent la numérotation `majeure.mineure.correctif`.

## [Non publié]

### Nouveautés
- Mises à jour plus simples : à l'ouverture, une fois par jour au plus, un panneau présente la nouvelle version et ce qui change. « Mettre à jour » télécharge, puis ouvre l'installeur d'Android.
- « Plus tard » laisse tranquille jusqu'au lendemain. Le panneau ne s'ouvre jamais pendant une copie, une lecture ou un coffre ouvert.
- Hors Wi-Fi, le panneau prévient que le téléchargement compte dans le forfait.
- La vérification est activée au départ. Elle se coupe dans Réglages, À propos.

### Corrections
- « Installer » attend la fin d'une copie en cours, au lieu de la couper en fermant XFiles.
- XFiles resté longtemps en mémoire recherche de nouveau les mises à jour.

## [1.3.0]

### Nouveautés
- Sauvegarde et synchronisation (Explorer, Outils) : relier un dossier du téléphone à un dossier d'un serveur ou d'un compte. Trois sens : sauvegarder, récupérer, ou les deux. À la demande, toutes les 6 heures, tous les jours ou toutes les semaines ; en Wi-Fi seulement si l'on veut, ou pendant la charge. Seul ce qui a changé voyage.
- Synchronisation : un fichier changé des deux côtés est gardé en deux versions. Les suppressions ne sont reportées que si on le demande ; nombreuses, elles attendent un accord.
- Synchronisation planifiée : un passage automatique ne dit rien ; une notification prévient seulement en cas de panne ou d'accord à donner.
- Gestion des applications (Explorer, Outils), dans un écran à part : chercher, ouvrir, enregistrer ou partager l'APK, voir les détails, désinstaller. Les fichiers « .apks » s'installent.
- Accès depuis un ordinateur (Explorer, Outils) : une page web accessible, protégée par un code à six chiffres, pour télécharger, envoyer, renommer et mettre à la corbeille depuis le navigateur d'un ordinateur du même réseau. L'échange n'est pas chiffré : à utiliser chez soi, pas sur un Wi-Fi public.
- Ouvrir avec XFiles : une autre app peut confier un fichier à XFiles (document, archive, son, vidéo, image). Retour ramène à cette app. À désactiver dans Réglages, Comportement.
- Serveurs et comptes : trier, chercher dans les sous-dossiers, mettre un dossier en favori, copier ou déplacer d'un serveur à l'autre.
- File d'attente : une copie demandée pendant une autre attend son tour, au lieu d'être refusée. « Opérations en attente » permet de la voir, de la faire passer en premier ou de la retirer.
- Tri par dossier : « Seulement pour ce dossier » dans le choix du tri.
- Recherche avancée : par type, date et taille, avec des jokers (étoile et point d'interrogation), et dans le texte des documents, avec un extrait.
- Informations des MP3 : titre, artiste, album, piste, année… d'un ou de plusieurs fichiers à la fois, avec numérotation.

### Corrections
- Une archive ouverte depuis une copie provisoire (serveur, autre app) s'extrait dans Téléchargements, et non dans un dossier caché.

## [1.2.0]

### Nouveautés
- Réglages, À propos, « Mes autres applications » : IndexNotes, Lisio et JellyAccess, à installer depuis XFiles ou à ouvrir si elles sont déjà là. La liste est écrite dans l'app : rien n'est demandé au réseau avant « Installer ».
- L'installation donne la taille et demande confirmation, annonce la progression par quarts, et s'annule à tout moment. XFiles vérifie la taille, le paquet et la signature du fichier ; en cas d'échec, il dit pourquoi et propose la page GitHub de l'application.

### Corrections
- L'annonce d'une mise à jour nomme l'écran « Réglages », comme dans l'app.

## [1.1.0]

### Nouveautés
- Mises à jour depuis l'app : Réglages, À propos, « Rechercher une mise à jour ». XFiles montre les nouveautés, télécharge le fichier qui convient au téléphone, puis ouvre l'installeur d'Android.
- Avant d'installer, XFiles vérifie l'empreinte du fichier, sa signature et son numéro ; un fichier abîmé ou d'une autre origine est refusé.
- Option « Vérifier automatiquement les mises à jour », désactivée au départ : une fois par jour au plus, à l'ouverture, avec une simple annonce.

## [1.0.1]

Correctifs issus d'un audit complet, et quelques nouveautés. Mise à jour conseillée à tous.

### Nouveautés
- SFTP : connexion par clé privée (OpenSSH, PEM, PuTTY), avec ou sans phrase secrète. La clé est gardée chiffrée sur le téléphone.
- Un fichier de serveur, de compte ou de coffre modifié dans une autre app : au retour, XFiles propose de l'enregistrer à sa place. Si l'original a changé entre-temps, les deux versions sont gardées.
- Scanner : si Android ferme XFiles en plein scan, les pages prises sont proposées à la réouverture du scanner (gardées sept jours au plus).
- Sans TalkBack : un bouton « ⋮ » sur chaque ligne montre toutes ses actions ; toucher le fil d'Ariane remonte vers un dossier parent. TalkBack ne voit pas ces boutons : rien ne change au balayage.
- Comptes en ligne et coffres : les fichiers passent directement, un transfert ne demande plus le double de place libre.

### Pertes de données
- Archives : annuler ou rater l'extraction d'une archive nommée « ...zip » ou « .zip » pouvait effacer le dossier qui la contient. C'est impossible désormais.
- Déplacer et remplacer : l'original n'est supprimé qu'après une copie complète et vérifiée ; un dossier illisible ou une clé débranchée ne passe plus pour un dossier vide.
- Éditeur de texte : le texte non enregistré survit au changement d'onglet, au verrouillage et au changement de thème ; « Enregistrer » écrit toujours le texte affiché.
- Renommage par lot interrompu : les fichiers retrouvent leur nom au démarrage suivant.
- Corbeille : un élément dont la fiche est perdue reste visible et récupérable.
- Listes de lecture : ajouter un morceau n'efface plus les morceaux absents ni les flux.
- Scanner : une page illisible fait échouer l'enregistrement, au lieu de manquer dans le PDF.

### Serveurs et comptes en ligne
- WebDAV : la lecture des dossiers, incompatible avec Android, est corrigée.
- Les envois et téléchargements continuent quand on quitte le dossier ou l'app, avec Annuler partout ; un envoi raté ne laisse plus de fichier tronqué.
- FTP et SFTP : une panne est annoncée, au lieu d'un dossier vide.
- Un fichier de comptes abîmé est mis de côté au lieu d'être effacé.

### Confidentialité
- Les coffres se ferment vraiment après cinq minutes en arrière-plan.
- Les photos d'un scan interrompu ne restent plus dans le cache.
- WebDAV refuse d'être redirigé vers une adresse non chiffrée ; XFiles refuse mieux qu'une autre app lui fasse ouvrir ses propres fichiers.
- Composants réseau de rclone mis à jour (Go 1.26.12, x/net, OpenTelemetry) : plus de faille connue.

### Au quotidien
- « Chapitre 2 » vient avant « Chapitre 10 ».
- Scanner : le deuxième scan d'une même session échouait ; la caméra s'éteint toujours en quittant ; caméra refusée définitivement : un bouton ouvre les réglages.
- Ajouter un second serveur ou un second coffre dans la même session fonctionne.
- Partager des milliers de fichiers affiche un message, au lieu de fermer l'app.
- Lecteur : s'arrête après cinq fichiers illisibles de suite.
- Les favoris suivent les fichiers renommés ; une date inconnue n'est plus lue « 1970 ».

## [1.0.0]

Première version publique : un gestionnaire de fichiers pensé d'abord pour TalkBack, dans l'esprit de l'app Fichiers d'iOS.

En bref :
- gestion des fichiers locaux, des archives (dont RAR 5 et ISO), des serveurs, des comptes en ligne et des coffres chiffrés ;
- lecteurs audio, vidéo et documents, reconnaissance de texte et scanner ;
- tout se fait au doigt et à l'oreille avec TalkBack, sans voir l'écran ;
- quatre lots de correctifs issus d'audits de sécurité et d'accessibilité, résumés à la fin de cette section.

### Parcourir
- Trois onglets en bas : Récents, Favoris, Explorer. Toucher l'onglet actif ramène à sa racine.
- Explorer : mémoire interne, carte SD et clé USB (annoncées quand on les branche ou les retire), corbeille, dossiers favoris.
- Chaque fichier ou dossier est un seul élément TalkBack : nom, type, taille, date.
- Fil d'Ariane avec des actions pour remonter directement vers un dossier parent.
- Tri par nom, date, taille ou type ; fichiers cachés affichables.

### Agir sur les fichiers
- Toutes les actions sont des actions personnalisées TalkBack : ouvrir avec, partager, renommer, copier, déplacer, compresser, favori, sélectionner, détails, mettre à la corbeille.
- Créer un dossier, renommer (l'extension n'est pas sélectionnée), avec des erreurs lues clairement.
- Sélection multiple : chaque ligne devient une case à cocher, le total est annoncé.
- Copier ou déplacer, puis « Coller ici » ou « Déplacer ici » dans le dossier de destination ; conflits de nom gérés (remplacer, garder les deux, ignorer, appliquer à tous).
- Corbeille par volume, restauration à l'emplacement d'origine, purge après 30 jours ; suppression définitive possible avec confirmation.
- Les opérations longues continuent en arrière-plan, avec notification de progression et bouton Annuler.

### Rechercher et retrouver
- Recherche par nom dans un dossier ou partout, sans tenir compte des majuscules ni des accents.
- Récents : fichiers ouverts depuis XFiles et fichiers modifiés ces 7 derniers jours.
- Favoris : dossiers et fichiers.

### Archives
- Parcourir une archive comme un dossier, ouvrir un fichier qu'elle contient : zip, 7z, tar, tar.gz, tar.bz2, tar.xz, gz, bz2, xz, RAR 4 et RAR 5, images disque ISO (lus par libarchive, licence BSD). Les RAR chiffrés sont reconnus mais ne peuvent pas être extraits.
- Archives protégées : le mot de passe est demandé, avec une case « Afficher le mot de passe » ; un mot de passe faux est annoncé.
- Extraire tout ou partie, compresser un élément ou une sélection en zip (mot de passe AES-256 facultatif), 7z ou tar.gz, avec le nom de son choix.

### Partager et échanger avec les autres apps
- « Enregistrer dans XFiles » depuis le menu Partager de n'importe quelle app : choisir le dossier, puis « Enregistrer ici ».
- XFiles peut servir de sélecteur de fichier (« Joindre un fichier ») : ouvrir un fichier le renvoie à l'app qui l'a demandé.
- Raccourci d'un dossier sur l'écran d'accueil.

### Catégories et nettoyage
- Racine de l'Explorer : Téléchargements, Images, Vidéos, Audio, Documents, Archives, Applications (APK), avec leur nombre de fichiers.
- Nettoyage et analyse : gros fichiers, doublons (contenu vérifié par empreinte SHA-256), anciens téléchargements, dossiers les plus lourds. Listes à cocher, « Garder le plus ancien de chaque groupe », espace libéré annoncé.
- Détails : taille totale d'un dossier, empreintes MD5 et SHA-256 d'un fichier, copiables.
- Dupliquer un fichier ou un dossier.
- Récents : dossiers parcourus récemment. Favoris : « Monter » et « Descendre » pour les réordonner.

### Lecteur audio et vidéo
- Lecteur intégré, pensé pour TalkBack : position en curseur (glisser haut ou bas : 10 secondes), « Aller à… », temps jamais relu en boucle.
- Lecture en arrière-plan, notification, écran verrouillé, casque et Bluetooth ; pause quand le casque est débranché.
- File du dossier, lecture aléatoire, répétition, vitesse de 0,5 à 3 fois, minuteur de sommeil avec fondu, reprise de position des longs fichiers.
- Listes de lecture m3u, m3u8 et pls (fichiers locaux et webradios), enregistrement de la file en m3u8, « Ajouter à une liste de lecture ».
- Mini-lecteur au-dessus des onglets.
- Vidéo : commandes toujours affichées avec TalkBack, choix de la piste audio (audiodescription signalée), sous-titres intégrés ou posés à côté (srt, vtt, ass), lecture des sous-titres par TalkBack en option, image dans l'image.
- Décodeur FFmpeg pour les formats que le téléphone ne lit pas (AC3, E-AC3, DTS, TrueHD…).

### Documents
- Lecteur intégré pour les textes (txt, code, Markdown, CSV), PDF avec texte, Word (docx), LibreOffice (odt), livres epub et pages web.
- Un élément TalkBack par paragraphe ; titres navigables par titres ; début de page des PDF annoncé « Page 3 sur 12 » ; tableaux lus « Nom : Bob, Ville : Lyon ».
- Liens, numéros de téléphone, courriels et adresses postales repérés : actions « Appeler », « Écrire à », « Ouvrir le lien », « Ouvrir l'adresse dans les cartes » ; « Copier le paragraphe ».
- Recherche dans le document (« Résultat 2 sur 7 »), sommaire, aller à une page, trois tailles de texte, reprise de la lecture là où on l'avait laissée.
- PDF protégés par mot de passe ; PDF scannés signalés, avec « Ouvrir avec ».
- Éditeur de texte (jusqu'à 2 Mo) : vrai champ de saisie Android, encodage et fins de ligne conservés, enregistrement sans risque, avertissement en quittant sans enregistrer. Bouton « Nouveau fichier texte » dans chaque dossier.

### Serveurs réseau
- Section « Serveurs » de l'Explorer : « Ajouter un serveur » (partage Windows ou NAS en SMB 2/3, SFTP, WebDAV comme Nextcloud, FTP et FTPS).
- « Tester la connexion » annonce le résultat ; mots de passe chiffrés par le Keystore d'Android, jamais sauvegardés.
- SFTP : empreinte de la clé du serveur à accepter la première fois, puis vérifiée ; alerte si elle change.
- Navigation dans les dossiers du serveur ; ouvrir un fichier le copie dans le téléphone (lecteur de documents, lecteur audio et vidéo…).
- Actions : Télécharger dans Téléchargements (dossiers compris), Partager, Renommer, Détails, Copier le chemin, Supprimer du serveur, Nouveau dossier ; « Envoyer ici » envoie le presse-papiers d'XFiles.
- Taille ou date inconnues du serveur : simplement pas lues (jamais « 0 octet » ni « 1970 »). Après une suppression, le focus va à l'élément voisin ; au retour d'un sous-dossier, sur ce sous-dossier.
- Avancement des transferts lu par paliers de 10 %, la barre gardant la valeur exacte.
- Transferts avec avancement et Annuler ; connexion rouverte toute seule après une coupure.
- WebDAV sans HTTPS : permis seulement vers un serveur du réseau local (adresse 192.168.x.x, 10.x.x.x, nom en .local…) ; vers Internet, HTTPS est exigé. SMB : chiffrement SMB 3 dès que le serveur le propose.

### Comptes en ligne
- « Ajouter un compte en ligne » : Google Drive, OneDrive, Dropbox, Box, pCloud, Yandex Disk, grâce à rclone intégré.
- Connexion dans le navigateur, puis lien « Revenir à XFiles » sur la page de fin ; « Annuler la connexion » pendant l'attente.
- Mêmes actions que pour un serveur : parcourir, ouvrir, télécharger, envoyer, renommer, supprimer, nouveau dossier, avec avancement et Annuler.
- Espace utilisé annoncé après la connexion et le test ; documents Google ouverts en .docx, .xlsx, .pptx.
- Jetons chiffrés (Keystore d'Android) ; « Retirer le compte » les efface du téléphone.

### Onglets et double panneau
- Réglages, section Explorer : « Onglets » et « Double panneau », désactivés par défaut.
- Onglets : barre en haut de l'Explorer, un élément par onglet (« Documents, onglet, sélectionné, 2 sur 3 »), action « Fermer l'onglet », bouton « Nouvel onglet » ; action « Ouvrir dans un nouvel onglet » sur les dossiers. Chaque onglet garde son dossier et son défilement.
- Double panneau : deux dossiers ensemble (côte à côte sur grand écran, l'un sous l'autre sinon), chacun avec son titre « Panneau 1 : Documents » ; le retour arrière agit sur le panneau utilisé.
- Actions « Copier vers… » et « Déplacer vers… » le dossier de l'autre panneau, sur un élément et sur la sélection ; le focus reste où l'on est.

### Données des applications (Shizuku)
- Dossiers Android/data, Android/obb et Android/media, grâce à l'application gratuite Shizuku (facultatif).
- Réglages, Sécurité, « Données des applications » : état annoncé (non installé, arrêté, autorisation à donner, actif) avec le bouton de l'étape suivante, et guide pas à pas (options pour les développeurs, débogage sans fil, appairage, redémarrage, téléphone rooté).
- « Afficher dans l'Explorer » ajoute l'entrée sous « Sur l'appareil ». Mêmes actions qu'un serveur : ouvrir, télécharger, envoyer ici, renommer, supprimer, nouveau dossier.

### Sécurité
- « Verrouiller XFiles » : empreinte, visage ou code du téléphone à l'ouverture, délai au choix (dès la sortie, 1, 5 ou 15 minutes) ; contenu masqué dans les applications récentes (Android 13 et plus), y compris tant qu'un coffre est ouvert.
- « Confirmer mon identité avant les serveurs » : une fois par utilisation, avant un serveur, un compte ou un coffre.
- Activer ou désactiver ces réglages demande l'identité.

### Coffres chiffrés
- « Nouveau coffre chiffré » dans l'Explorer : sur le téléphone (Documents, Coffres XFiles) ou dans un compte en ligne ; contenus et noms chiffrés par rclone (type crypt, compatible avec rclone sur ordinateur).
- Mot de passe jamais enregistré en clair ; « Utiliser l'empreinte la prochaine fois » le scelle par une clé du Keystore qui exige l'empreinte (perdu si les empreintes changent : le mot de passe reste valable).
- Coffre refermé après cinq minutes hors d'XFiles, au verrouillage de l'app, ou par « Verrouiller le coffre » ; les copies déchiffrées ouvertes depuis le coffre sont alors effacées.
- « Déplacer » puis « Envoyer ici » dans un coffre (ou un serveur) supprime l'original une fois envoyé.
- Actions de la ligne : Verrouiller le coffre, Ne plus utiliser l'empreinte, Retirer le coffre (les fichiers chiffrés restent).

### Renommage par lot
- Depuis la sélection : bouton « Renommer ».
- Rechercher et remplacer (texte ou expression régulière, avec groupes $1…), ou modèle avec balises {nom}, {n}, {date}, {ext} ; numéro de départ et nombre de chiffres.
- Majuscules et minuscules (tout en minuscules, majuscules, première lettre des mots…), extension gardée par défaut.
- Aperçu ligne par ligne (« IMG_001.jpg devient Vacances 01.jpg »), conflits signalés, résumé annoncé à la fin de la frappe.
- Renommage en deux temps (les échanges de noms marchent), retour arrière en cas d'échec, « Annuler le renommage ».

### Reconnaissance de texte
- Photos, captures d'écran et PDF scannés : « Reconnaître le texte » (action sur le fichier, ou bouton du lecteur quand un PDF n'a pas de texte).
- Moteur libre PaddleOCR PP-OCRv5 (latin : français, accents, ponctuation), entièrement sur le téléphone ; modèles de 13 Mo téléchargés une seule fois, avec accord, et vérifiés.
- Page penchée, tournée ou à l'envers : redressée automatiquement. Lignes recollées en paragraphes, césures supprimées.
- Résultat dans le lecteur de documents (recherche, liens, numéros, copier) ; on lit la première page pendant que la suite est reconnue ; « Enregistrer le texte » crée un .txt à côté ; résultat gardé en cache.
- Réglages : état des modèles, téléchargement, suppression.

### Scanner de documents
- Bouton « Créer » des dossiers (regroupe Nouveau dossier, Nouveau fichier texte et Scanner un document).
- Guidage vocal pendant le cadrage, d'après le texte vu par la caméra : « Texte coupé en haut », « Trop près », « Trop loin », « Page bien cadrée, ne bougez plus » ; annonce seulement quand le conseil change.
- Photo automatique quand la page est bien cadrée et immobile (désactivable), bouton « Prendre la photo », lampe.
- Plusieurs pages ; chaque page est reconnue aussitôt et son début annoncé ; « Supprimer la dernière page ».
- « Terminer » : PDF cherchable (photo + texte invisible) enregistré dans le dossier, ouvert aussitôt dans le lecteur.

### Réglages
- Confirmation avant la corbeille (désactivable), fichiers cachés, informations sur la version et la licence.
- Annoncer la position dans les listes (« 3 sur 12 »), sons de confirmation discrets (réussite, échec), tous deux désactivables.
- Lecteur : lecteur intégré ou habituel, durées de recul et d'avance, lecture des sous-titres.
- Documents : lecteur de documents intégré ou application habituelle.

### Accessibilité, garanties vérifiées par des tests
- Récents, Recherche, Favoris et Catégories (Images, Vidéos…) ont maintenant les mêmes actions que l'Explorer :
  - Renommer, Copier, Déplacer, Dupliquer, Compresser, Favori, Détails, Mettre à la corbeille, et selon le fichier Reconnaître le texte, file de lecture, Extraire ;
  - « Sélectionner » et un bouton « Sélectionner » en haut : sélection multiple avec cases à cocher, puis Copier, Déplacer, Renommer, Partager, Compresser, Corbeille ;
  - en plus, « Retirer de l'historique » dans les Récents et « Retirer des favoris » dans les Favoris, sur une ligne ou sur toute la sélection ;
  - après une suppression, le focus va au voisin ; un élément renommé garde sa place, et les favoris et l'historique suivent son nouveau nom.
- Corbeille : action « Sélectionner » et bouton « Sélectionner » ; Restaurer ou Supprimer définitivement plusieurs éléments d'un coup.
- Serveurs, comptes en ligne et Android/data :
  - action « Ouvrir avec » sur un fichier ;
  - sélection multiple, puis Télécharger, Partager ou Supprimer du serveur tous les éléments cochés, avec un seul bilan.
- Contenu d'une archive : actions Partager et Détails ; sélection multiple pour extraire ou partager plusieurs éléments en une seule opération.
- Racine de l'Explorer : « Ouvrir dans un nouvel onglet » sur un dossier favori (onglets activés).
- Un seul arrêt TalkBack par ligne, lu dans l'ordre nom, type, taille, date. Une taille ou une date inconnue n'est pas lue.
- Toutes les actions passent par les actions personnalisées TalkBack, y compris pour les serveurs, les favoris, la corbeille et les onglets.
- Le focus est replacé de façon prévisible :
  - au retour d'un dossier, sur ce dossier ;
  - après une suppression, sur le voisin ;
  - après un renommage, sur l'élément renommé ;
  - à l'ouverture du double panneau, un seul focus.
- Les progressions se taisent pendant l'opération. Elles sont lues par paliers de 10 % quand on y place le focus, avec un bilan unique à la fin.

### Sécurité et robustesse (audits)
- **Fichiers** :
  - suppressions, copies, calculs de taille, archives et recherche ne suivent jamais les liens symboliques ;
  - chaque suppression est confinée à son dossier (chemin canonique suivi du séparateur) ;
  - les racines Android/data, obb et media sont protégées.
- **Noms venus de l'extérieur** (serveurs, archives, autres apps) :
  - ils ne peuvent pas sortir du dossier de destination ;
  - les raccourcis entrants n'ouvrent qu'un dossier du stockage partagé, jamais une route interne ni un dossier privé de l'app.
- **Archives** : libarchive compilée depuis des sources figées et vérifiées. Les archives démesurées (bombes de décompression) sont confirmées avant l'extraction. Une extraction ratée ne laisse rien de partiel.
- **Collage** : l'espace libre et la limite de 4 Go du FAT32 sont vérifiés avant de commencer, avec des messages distincts. Un remplacement annulé laisse l'original intact.
- **Coffres** : à la fermeture, sont effacés :
  - les copies déchiffrées ;
  - le texte reconnu ;
  - les aperçus d'archives ;
  - les entrées des Récents et les positions de lecture.

  Le média d'un coffre s'affiche « Fichier du coffre » hors d'XFiles. L'aperçu des applications récentes est masqué, aussi sous Android 11 et 12.
- **Réseau** :
  - SFTP : empreinte vérifiée ;
  - FTPS : certificat à approuver ;
  - SMB 3 : signé et chiffré ;
  - WebDAV : analyse protégée contre XXE, adresses complètes comprises, HTTP en clair limité au réseau local ;
  - session réseau abandonnée après une annulation ;
  - pont rclone plafonné à 128 Mio de mémoire, connexion OAuth avec PKCE.
- **Lecture** : seules les applications de confiance peuvent piloter le lecteur.
- **Interface** : les tris de grands dossiers ne bloquent plus l'écran. L'annulation des coroutines est toujours propagée.
- **Construction** :
  - actions de la CI épinglées par SHA ;
  - droits en lecture seule ;
  - clé de signature effacée en fin de job ;
  - lint bloquant ;
  - contrôle des licences (aucune dépendance incompatible avec la GPL-3.0) ;
  - tests JVM et Go avec le détecteur de concurrence.
