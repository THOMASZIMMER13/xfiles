# Recette rapide avant une version (15 minutes)

À faire sur un vrai téléphone, avec TalkBack : ce que les essais automatiques ne peuvent pas juger, et ce qui ferait
le plus de dégâts en cas de panne. Mise à jour pour la 1.3.0. Le protocole complet reste [RECETTE.md](RECETTE.md).
Si un test échoue, ne pas publier : noter le numéro du test et ce que TalkBack a dit.

Notation :
- **D** : toucher deux fois.
- **Actions** : menu des actions TalkBack (balayer vers le haut puis vers la droite, ou trois doigts).
- Les guillemets donnent ce que TalkBack doit dire. Un `…` remplace un nom ou une valeur qui varie.

## 0. Préparation (2 min)

- Installer l'APK release signé de la CI par-dessus la version précédente, puis activer TalkBack. Les réglages, les favoris et les serveurs sont toujours là.
- Dans Téléchargements, avoir un fichier d'au moins 1 Go (une vidéo, par exemple) et une photo.
- Dans Documents, créer un dossier `Essai` avec trois petits fichiers sans importance, dont un texte.
- Avoir un serveur ou un compte déjà ajouté dans XFiles, et un ordinateur sur le même Wi-Fi.
- Créer un coffre qui contient un fichier audio (mp3), puis le fermer.

## 1. Copie et file d'attente (3 min)

**1.1 Copie longue**
- Action : sur le fichier de 1 Go, Actions, puis Copier. Ouvrir Documents, puis D sur « Coller ici ».
- TalkBack dit : « Copie de … vers Documents ». Ensuite, il se tait.
- Placer le focus sur le bandeau du bas, en sortir, puis y revenir.
- Réussi si aucune annonce ne vient seule pendant la copie, et si le pourcentage lu est toujours un multiple de 10.

**1.2 Deuxième opération**
- Action : pendant cette copie, copier la photo dans un autre dossier.
- TalkBack dit : « En attente : … Elle commencera après l'opération en cours. »
- Réussi si la photo est copiée ensuite, et si chaque bilan est lu une seule fois.

**1.3 Annulation**
- Action : relancer la copie de 1 Go, choisir « Garder les deux », puis D sur « Annuler » dans le bandeau.
- TalkBack dit : « Opération annulée. »
- Réussi si Documents ne contient pas de copie partielle.

## 2. Sauvegarde et synchronisation (4 min)

**2.1 Créer la tâche**
- Action : Explorer, Outils, « Sauvegarde et synchronisation », puis « Nouvelle tâche ». Choisir le dossier `Essai` du téléphone, un dossier vide du serveur, « Synchroniser dans les deux sens », puis Enregistrer. Laisser « Reporter aussi les suppressions » décochée.
- TalkBack dit : « Tâche Essai enregistrée. »
- Réussi si, après chaque choix de dossier, le focus revient sur la ligne du dossier choisi et, à la fin, sur la nouvelle tâche.

**2.2 Lancer deux fois**
- Action : sur la tâche, Actions, puis « Lancer maintenant ». Recommencer une fois le bilan lu.
- TalkBack dit : « Essai : 3 fichiers envoyés. », puis « Essai : déjà à jour. »

**2.3 Changement des deux côtés**
- Action : modifier le fichier texte sur le téléphone, et le même fichier, autrement, sur le serveur. Relancer.
- TalkBack dit : « … 1 fichier changé des deux côtés : les deux versions sont gardées. »
- Réussi si les deux textes existent, l'un sous le nom « … (autre version du …) ».

## 3. Accès depuis un ordinateur (2 min)

- Action : Outils, « Accès depuis un ordinateur », puis Démarrer. Ouvrir l'adresse dans le navigateur de l'ordinateur et taper le code.
- TalkBack dit : « Accès ouvert. Adresse : … Code : … », le code chiffre par chiffre.
- Réussi si :
  - l'adresse et le code se relisent, chacun en un seul arrêt ;
  - un fichier envoyé depuis l'ordinateur arrive sur le téléphone ;
  - après « Arrêter l'accès », la page ne répond plus.

## 4. Coffre (2 min)

**4.1 Écran verrouillé**
- Action : ouvrir le coffre, puis D sur le mp3. Verrouiller le téléphone, puis le réveiller sans le déverrouiller.
- TalkBack dit, sur l'écran verrouillé et dans la notification : « Fichier du coffre ».
- Réussi si le vrai nom n'est lu nulle part hors d'XFiles.

**4.2 Applications récentes et fermeture**
- Action : ouvrir l'écran des applications récentes. Revenir, puis, sur la ligne du coffre, Actions, « Verrouiller le coffre ».
- Réussi si l'aperçu d'XFiles est vide ou noir, et si le mp3 n'apparaît pas dans Récents.

## 5. Échanges avec les autres applications (2 min)

**5.1 Ouvrir avec XFiles**
- Action : depuis Messages ou Gmail, ouvrir un PDF et choisir XFiles.
- Réussi si le document se lit et si Retour ramène à l'application de départ.

**5.2 Partager**
- Action : dans XFiles, partager la photo par Messages, l'envoyer, puis faire le geste Retour jusqu'à XFiles.
- Réussi si l'on revient dans le même dossier, sur la photo.

**5.3 Gestion des applications**
- Action : Outils, « Gestion des applications ». Balayer sur trois applications.
- Réussi si chaque application est un seul arrêt.

## Bilan

| Test | Résultat | Remarque |
|------|----------|----------|
| 1.1 à 1.3 | | |
| 2.1 à 2.3 | | |
| 3 | | |
| 4.1 à 4.2 | | |
| 5.1 à 5.3 | | |

Quand la version touche au double panneau, à Android/data, aux clés USB ou à la Galerie, ajouter les parties 6 et 14 de
[RECETTE.md](RECETTE.md).
