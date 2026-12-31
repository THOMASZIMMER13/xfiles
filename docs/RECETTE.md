# Recette sur téléphone réel

Protocole à dérouler avant chaque version publiée (tag `v*`), avec TalkBack activé, sur l'APK
release signé produit par la CI. Chaque ligne se coche ; un échec bloque la version.

Appareils conseillés : un téléphone récent (Android 14 ou plus, arm64) et, si possible, un plus
ancien (Android 11, arm64 ou armv7). Réglages TalkBack : verbosité par défaut, indications activées.

Notation : **D** = toucher deux fois, **G/D** = balayer à gauche/à droite,
**Actions** = menu des actions personnalisées (balayer haut puis droite, ou trois doigts).

## 1. Installation et premier lancement

- [ ] L'APK s'installe par-dessus la version précédente sans perte des réglages ni des favoris.
- [ ] Au premier lancement, la demande « Accès à tous les fichiers » est annoncée clairement ; la refuser puis l'accepter fonctionne.
- [ ] Le premier élément lu est le titre de l'écran, annoncé comme titre.

## 2. Explorer et lignes de fichiers

- [ ] Chaque fichier est un seul arrêt TalkBack, lu dans l'ordre : nom, type, taille, date.
- [ ] Un dossier est lu : nom, « dossier », nombre d'éléments, date.
- [ ] Aucune ligne n'annonce « 0 octet » pour un fichier de taille inconnue, ni « 1970 ».
- [ ] Les actions d'un fichier : Ouvrir avec, Partager, Renommer, Copier, Déplacer, Dupliquer, Compresser, Favori, Sélectionner, Détails, Mettre à la corbeille.
- [ ] Mettre un fichier à la corbeille : le focus va au fichier suivant (au précédent pour le dernier, au titre si le dossier est vide).
- [ ] Renommer : le focus revient sur l'élément renommé ; l'extension n'est pas sélectionnée.
- [ ] Retour arrière depuis un sous-dossier : le focus revient sur ce sous-dossier.
- [ ] Fil d'Ariane : ses actions remontent directement à un dossier parent.

## 3. Sélection, copie, conflits

- [ ] Sélectionner : les lignes deviennent des cases à cocher, le total est annoncé.
- [ ] Copier puis « Coller ici » : la progression ne bavarde pas (paliers de 10 % seulement en y plaçant le focus), le bilan est annoncé à la fin.
- [ ] Conflit de nom : titre lu comme titre ; Remplacer, Garder les deux, Ignorer, Annuler le collage accessibles ; « Appliquer à tous » est une case à cocher.
- [ ] Annuler une copie longue : l'original est intact, aucun fichier `.xfiles-remplace-…` ne reste.
- [ ] Copier un fichier de plus de 4 Go vers une carte SD ou une clé en FAT32 : refus annoncé avant de commencer.
- [ ] Copier plus que la place libre : « Pas assez d'espace libre » annoncé avant de commencer.
- [ ] Dossier de 10 000 fichiers ou plus (DCIM/Camera) : ouverture et changement de tri sans blocage de TalkBack.

## 4. Archives

- [ ] Parcourir un zip, un 7z, un RAR 4, un RAR 5 et une image ISO comme des dossiers.
- [ ] Extraire tout et un seul élément de chacun.
- [ ] Dans une archive : « Sélectionner », cocher deux fichiers, « Extraire » : un seul bilan ; « Partager » sur la sélection ; « Détails » sur un élément.
- [ ] Un RAR chiffré annonce clairement qu'il ne peut pas être extrait.
- [ ] Zip protégé : le mot de passe est demandé une fois, puis oublié après avoir quitté l'archive.
- [ ] Archive très compressée (bombe de test, ratio > 100, plus de 1 Gio) : une confirmation est demandée ; « Annuler » ne laisse rien.
- [ ] Extraction sur un stockage presque plein : message « espace insuffisant », rien de partiel.

## 5. Serveurs, comptes et coffres

- [ ] SFTP : empreinte à accepter la première fois ; changement d'empreinte signalé comme danger.
- [ ] FTPS avec certificat auto-signé : confiance demandée, puis mémorisée.
- [ ] Ligne distante : Télécharger, Partager (fichier), Renommer, Détails, Copier le chemin, Supprimer du serveur.
- [ ] Après suppression distante, le focus va au voisin ; au retour d'un sous-dossier distant, sur ce sous-dossier.
- [ ] Détails d'un élément distant : pas de taille ni de date inventées.
- [ ] Dossier distant : « Sélectionner », cocher trois fichiers, « Télécharger » : un seul bilan, les fichiers sont dans Téléchargements.
- [ ] Dossier distant : sélection puis « Supprimer du serveur » : confirmation avec le nombre, bilan, focus sur le voisin.
- [ ] Fichier distant : « Ouvrir avec » propose les applications du téléphone.
- [ ] Google Drive, OneDrive, Dropbox : connexion dans le navigateur, retour dans XFiles, listage.
- [ ] Coffre : mauvais mot de passe annoncé comme tel ; serveur injoignable annoncé comme panne, pas comme mauvais mot de passe.
- [ ] Coffre ouvert : l'aperçu de l'app est masqué dans les applications récentes.

- [ ] WebDAV en HTTP vers un NAS du réseau local (192.168.x.x) : listage correct ; vers une adresse Internet : refus expliqué.
- [ ] Serveur WebDAV renvoyant des adresses complètes (IIS, certains NAS) : listage correct.
- [ ] Média lu depuis un coffre : la notification et l'écran verrouillé affichent « Fichier du coffre », l'app annonce le vrai nom.
- [ ] Fermer les coffres : le fichier ouvert depuis un coffre n'apparaît pas dans les Récents.

## 6. Double panneau et onglets

- [ ] Double panneau : à l'ouverture, un seul élément reçoit le focus, dans le panneau actif.
- [ ] Les onglets sont lus « nom, onglet, sélectionné, 2 sur 3 » ; « Fermer l'onglet » n'existe que s'il y en a plusieurs.
- [ ] « Copier vers l'autre panneau » et « Déplacer vers l'autre panneau » fonctionnent.

## 7. Recherche, favoris, corbeille, récents

- [ ] Recherche : résultats lus avec leur dossier ; actions Afficher dans le dossier, Ouvrir avec, Partager.
- [ ] La recherche ne boucle pas sur un dossier contenant un lien symbolique vers son parent.
- [ ] Récents, Recherche, Favoris et Catégories : une ligne propose Renommer, Copier, Déplacer, Sélectionner, Détails et, en dernier, Mettre à la corbeille.
- [ ] Récents : « Mettre à la corbeille » sur un fichier ouvert récemment ; le focus va au voisin et le fichier quitte l'historique.
- [ ] Catégorie Images : « Sélectionner », cocher trois photos, « Corbeille » ; « 3 éléments mis à la corbeille. » ; le focus va à la photo suivante.
- [ ] Favoris : sélection de deux favoris, puis « Retirer des favoris » ; les fichiers eux-mêmes restent.
- [ ] Renommage par lot depuis les Récents avec des fichiers de deux dossiers : refus expliqué.
- [ ] Favoris : Monter, Descendre, Retirer ; le focus suit l'élément déplacé.
- [ ] Corbeille : Restaurer, Supprimer définitivement ; un élément revient à son emplacement d'origine.
- [ ] Corbeille : « Sélectionner », cocher deux éléments, « Restaurer » ; « 2 éléments restaurés… » ; le focus va au voisin.

## 8. Lecteurs

- [ ] Audio : lecture écran éteint, notification, casque ; le titre d'un média de coffre n'apparaît pas dans une app tierce de contrôle.
- [ ] Vidéo : commandes toujours visibles avec TalkBack, piste d'audiodescription signalée.
- [ ] Documents : un paragraphe par arrêt, navigation par titres, « Page 3 sur 12 ».

## 9. Sécurité de l'app

- [ ] Verrouillage XFiles : écran « XFiles est verrouillé » lu comme titre, bouton Déverrouiller.
- [ ] Sans verrouillage d'écran sur le téléphone : « Désactiver le verrouillage et ouvrir » proposé.
- [ ] Ajouter une empreinte au téléphone : l'empreinte d'un coffre est redemandée une fois, sans erreur.

## 10. Correctifs de la 1.0.1

- [ ] Éditeur : écrire une phrase sans enregistrer, changer d'onglet, revenir : la phrase est là. Enregistrer, fermer, rouvrir : elle est lue.
- [ ] Extraire une archive nommée « ...zip », puis Annuler : le dossier et ses fichiers sont toujours là.
- [ ] WebDAV : ajouter un serveur, ouvrir un dossier, télécharger un fichier.
- [ ] Serveur : envoyer un gros fichier, quitter le dossier : la bannière de transfert reste, avec Annuler ; un seul bilan est lu à la fin.
- [ ] Coffre ouvert, app en arrière-plan plus de cinq minutes : au retour, « coffre verrouillé ».
- [ ] Scanner : enregistrer un premier scan, puis en faire un second sans fermer l'app.
- [ ] Scanner, caméra refusée deux fois : le bouton « Ouvrir les réglages d'XFiles » ouvre la bonne page ; au retour, la caméra marche.
- [ ] Un dossier avec « Chapitre 2 » et « Chapitre 10 » : le 2 est lu en premier.
- [ ] Ajouter deux serveurs de suite sans fermer l'app : les deux sont dans la liste.
- [ ] SFTP par clé : « Choisir un fichier de clé », puis « Tester la connexion ». Avec une phrase secrète fausse, l'erreur le dit.
- [ ] Fichier texte d'un serveur : « Ouvrir avec », le modifier et l'enregistrer dans l'autre app, revenir : « Enregistrer les modifications ? ». Enregistrer, puis rouvrir : la modification est là.
- [ ] Même chose avec un fichier de coffre, puis « Verrouiller » : la version modifiée est dans le coffre.
- [ ] Scanner : prendre deux pages, fermer XFiles depuis les applications récentes, rouvrir le scanner : « Reprendre le scan interrompu ? ».
- [ ] TalkBack : balayer une liste de fichiers ; un seul arrêt par ligne, le bouton « ⋮ » n'est jamais lu.
- [ ] TalkBack désactivé : toucher « ⋮ » sur un fichier, un serveur et un coffre ; le menu montre les mêmes actions.
- [ ] Compte en ligne : télécharger puis envoyer un gros fichier ; la progression est lue par dizaines.

## 11. Mises à jour (1.1.0)

- [ ] Réglages, À propos : « Rechercher une mise à jour ». Sans version plus récente : « XFiles est à jour. »
- [ ] Mode avion : « GitHub ne répond pas. Vérifiez la connexion à Internet. »
- [ ] Version plus récente publiée : les nouveautés se lisent ligne par ligne ; « Mettre à jour » ; progression lue par dizaines ; « Annuler » arrête tout de suite.
- [ ] Première fois : « Autoriser l'installation » ouvre le bon réglage ; au retour, le téléchargement part, puis l'installeur d'Android s'ouvre.
- [ ] Après l'installation : nouveau numéro dans À propos, réglages, favoris et serveurs gardés.
- [ ] À l'ouverture, version plus récente publiée : le panneau s'ouvre seul, focus sur son titre ; « Plus tard », puis rouvrir XFiles : il ne revient pas avant le lendemain.
- [ ] Ouvrir XFiles en partageant un fichier depuis une autre app, ou pendant une lecture : pas de panneau.

## 12. Mes autres applications (1.2.0)

- [ ] Réglages, À propos : titre « Mes autres applications », puis deux arrêts par application : « Lisio, Livres audio…, Non installée », puis « Installer, Lisio ».
- [ ] Installer : « Installer Lisio ? » avec la taille ; « Annuler » ne télécharge rien.
- [ ] Installer : progression lue à 0, 25, 50 et 75 %, puis « Lisio est prête. Confirmez l'installation dans la fenêtre d'Android. » Le focus reste sur le bouton, devenu « Annuler, Lisio ».
- [ ] Annuler pendant le téléchargement : « Installation annulée. »
- [ ] Refuser dans la fenêtre d'Android : « Installation annulée. »
- [ ] Accepter : « Lisio est installée. », puis « Ouvrir, Lisio », qui l'ouvre.
- [ ] Mode avion : « Lisio n'est pas installée. GitHub ne répond pas… », et le bouton « Page GitHub, Lisio ».
- [ ] Désinstaller Lisio, revenir dans XFiles : « Non installée ».
- [ ] Rien sur ces applications ailleurs dans XFiles.

## 13. Nouveautés de la 1.3.0

Ouvrir avec XFiles
- [ ] Depuis Messages ou Gmail, ouvrir un PDF, un MP3, un ZIP : XFiles est proposé, l'ouvre, et Retour ramène à l'autre app.
- [ ] « Enregistrer une copie » : le fichier est dans Téléchargements.
- [ ] Réglages, Comportement, interrupteur coupé : XFiles n'est plus proposé.

Serveurs
- [ ] Dossier d'un serveur : trier, chercher, ajouter aux favoris ; le favori s'ouvre depuis Favoris.
- [ ] Copier un dossier d'un serveur, le coller dans un autre serveur ou compte ; le bilan est lu une fois.

File d'attente et tri
- [ ] Pendant une grosse copie, en demander une autre : « … en attente ». Le bouton des opérations en attente ouvre la liste ; la passer en premier, la retirer.
- [ ] Tri « Seulement pour ce dossier » : gardé en revenant, les autres dossiers ne changent pas.

Recherche et MP3
- [ ] Recherche avec filtre « Documents, 7 derniers jours », puis un mot contenu dans un PDF : l'extrait est lu.
- [ ] Deux MP3 cochés, « Modifier les informations du MP3 » : changer l'album, enregistrer ; les autres champs n'ont pas bougé, le son non plus.

Gestion des applications
- [ ] Outils, « Gestion des applications » : une application, un arrêt. Désinstaller : le focus va à la voisine.

Accès depuis un ordinateur
- [ ] Démarrer : l'adresse et le code sont annoncés, puis relisibles. Sur le PC, avec NVDA : code, liste, envoi, renommage, corbeille.
- [ ] Écran du téléphone éteint pendant un gros envoi : il va au bout. « Arrêter » coupe la page.

Sauvegarde et synchronisation
- [ ] Nouvelle tâche vers le NAS, sur un dossier de trois fichiers sans importance ; « Lancer maintenant » : « 3 fichiers envoyés ».
- [ ] Relancer : « déjà à jour ».
- [ ] Deux sens : modifier le même fichier des deux côtés, lancer ; les deux versions sont là, des deux côtés.
- [ ] Tâche planifiée toutes les 6 heures : le lendemain, « dernier passage » a une heure récente, sans aucune annonce entre-temps.
- [ ] Mot de passe du serveur faux : une seule notification.

## 14. Android/data, clé USB et Galerie

- [ ] Shizuku actif : dans Android/media, dossier d'une messagerie, créer `xfiles-test`, y envoyer une photo, puis le supprimer. Le focus va au voisin, le reste du dossier est intact.
- [ ] Brancher une clé USB, l'Explorer étant ouvert : « Nouvel emplacement : … », sans rien toucher. La débrancher : « Emplacement retiré : … ».
- [ ] Photo copiée sur la clé : lisible ensuite sur un ordinateur.
- [ ] Photo copiée dans DCIM ou Pictures : visible dans la Galerie en moins de 10 secondes ; mise à la corbeille dans XFiles, elle en disparaît, sans vignette vide.

## 15. Bilan

| Appareil | Android | APK | Date | Résultat | Remarques |
|----------|---------|-----|------|----------|-----------|
|          |         |     |      |          |           |
