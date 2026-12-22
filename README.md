# Photo Orbit

Application Android simple qui prend des photos et les enregistre directement dans
**`Pictures/MesPhotos`** sur le téléphone (`/storage/emulated/0/Pictures/MesPhotos`).

## Appareil photo

- Le bouton rond en bas au centre prend la photo, avec le bruit de déclencheur habituel.
  Les **boutons de volume** font la même chose.
- **Toucher l'aperçu** fait la mise au point et règle la lumière à cet endroit (un cercle s'affiche).
- **Zoom** : pince l'aperçu avec deux doigts, ou touche **0.5× / 1× / 2×** au-dessus des modes
  (0.5× seulement si le téléphone a un objectif grand-angle).
- **Luminosité** : après avoir touché l'aperçu, un curseur ☀ apparaît quelques secondes pour
  éclaircir ou assombrir.
- **Rafale** : garde le doigt appuyé sur le bouton photo (mode Normal) ; les photos s'enchaînent
  jusqu'à ce que tu lâches (60 au plus).
- **Dossier en un geste** : touche le nom du dossier en haut à gauche (même ligne que le flash) pour passer à un autre
  dossier, en créer un nouveau ou gérer tes dossiers.
- **QR codes** : en mode Normal, l'appareil photo les repère tout seul ; touche le bandeau jaune
  pour ouvrir le lien, appeler, écrire ou copier le texte (mot de passe Wi-Fi…).
- En haut à droite : **retardateur** (désactivé → 3 s → 10 s ; rappuie sur le bouton photo pour
  annuler), **flash** (auto → activé → désactivé ; pas de flash en mode Nuit), **caméra avant / arrière**
  et le menu **⋮**.
- Menu ⋮ : **Grille** (règle des tiers), **Niveau** (la ligne devient verte quand le téléphone
  est droit), **Lire les QR codes**, **Selfie miroir** (selfies enregistrés comme dans
  l'aperçu) et **Format** 4:3, 16:9 ou 1:1 (la photo est cadrée exactement comme l'aperçu).
- **Raccourci rapide** : dans le volet des réglages rapides (là où il y a le Wi-Fi), touche le
  crayon ✏ et ajoute la tuile **Photo Orbit** : elle ouvre l'appareil photo en un geste.
- En bas à gauche : **miniature de la dernière photo ou vidéo** ; touche-la pour l'ouvrir.
- Barre de modes au-dessus du bouton photo :
  - **Portrait** : ML Kit repère la ou les personnes et floute le fond ; un curseur **Flou**
    règle la force du flou. S'il n'y a personne, la photo est enregistrée sans flou.
  - **Nuit** : 6 photos fusionnées (alignées, bruit réduit, éclaircies). Les zones qui bougent
    pendant la prise reprennent la première photo pour éviter les « fantômes ». Tiens le
    téléphone immobile 2 à 3 secondes.
  - **Vidéo** : le bouton devient rouge ; appuie pour démarrer, puis pour arrêter. La durée
    s'affiche en haut. Avec le flash sur « activé », la lampe reste allumée pendant la vidéo.
  - **HDR**, **Portrait tél.**, **Nuit tél.** : modes du téléphone (CameraX Extensions),
    affichés seulement si le téléphone les accepte.
- Les photos Nuit et Portrait gardent les informations de la photo d'origine (modèle du
  téléphone, date, exposition…).
- Les réglages (caméra, mode, flash, retardateur, format, grille, flou) sont gardés.

## Mes dossiers (où sont enregistrées les photos)

Touche le nom du dossier en haut de l'écran, ou menu **⋮** → **Choisir ou créer un dossier**.
L'écran **Mes dossiers** montre en jaune où vont tes prochaines photos, puis tes dossiers en
cartes, avec leur dernière photo (ou un emoji assorti au nom quand ils sont vides) :

- touche une carte pour y ranger tes prochaines photos (marquée **✓ Actif**) ;
- **+ Nouveau dossier** : tape un nom ou choisis une idée (Vacances, Famille, Animaux…) ;
- **⋮** sur une carte : **Ranger les photos ici**, **Renommer**, **Supprimer le dossier** ;
- **Choisir un autre dossier du téléphone…** : n'importe quel dossier du téléphone ou de la carte SD.

Supprimer propose de **supprimer le dossier du téléphone** (avec ses photos et vidéos, après
une deuxième confirmation), ou de **seulement l'enlever de la liste** (tout reste sur le
téléphone). Les sous-dossiers et les dossiers principaux (DCIM, Pictures…) ne sont jamais
supprimés. Renommer et supprimer un dossier demandent, sur Android 11 et plus, l'autorisation
« Accès à tous les fichiers ».

Il faut garder au moins un dossier dans la liste. Par défaut : `Pictures/MesPhotos`.

## Galerie par dossier

Le menu **⋮** → **Galerie** affiche la liste des dossiers du téléphone qui contiennent des
photos ou des vidéos (▶ sur les vidéos), avec une miniature et le nombre de photos. Le dossier de destination est en tête
de liste (★). Appuie sur un dossier pour voir uniquement ses photos, puis sur une photo
pour l'afficher en plein écran : glisse à gauche ou à droite pour passer aux autres photos
du même dossier.

En plein écran : **pince ou touche deux fois** pour zoomer ; ▶ lance une vidéo. En bas :
**Partager**, **Favori** ♥ (dossier « ♥ Favoris » en tête de la galerie), **Retoucher**,
**Infos** (date, taille, appareil, réglages, lieu avec « Voir sur la carte ») et **Supprimer**.

**Retoucher** : **Pivoter**, **Recadrer** (libre, 1:1, 4:3, 16:9…, glisse les coins), **Filtres**
(Noir et blanc, Sépia, Éclatant, Chaud, Froid, Lumineux, Rétro). **Enregistrer** crée une
copie retouchée à côté de l'original, qui n'est jamais modifié.

**Sélection** : appui long sur une photo de la grille, puis touche les autres. En haut :
**partager**, **favori** ♥, **déplacer ou copier** vers un de tes dossiers, **supprimer**.

**Corbeille** (Android 11 et plus) : les photos supprimées vont dans la corbeille et y restent
30 jours. Le bouton **Corbeille** en bas de la liste des dossiers permet de les **restaurer**
ou de les supprimer définitivement. Sur Android 10 et moins, la suppression est définitive.

La corbeille 🗑 à droite d'un dossier propose d'**effacer aussi ses photos**, ou de
**seulement l'enlever de la galerie** (il est alors masqué ; le bouton « Réafficher » en
bas de la liste le fait revenir).

## Déplacer automatiquement les photos de l'appareil photo

Touche le bouton **🔄 Auto** en haut à gauche, à côté du dossier (vert quand c'est activé, avec le
nombre de photos rangées) : **Activer / Désactiver**, ou **Ouvrir l'écran Déplacement auto**. L'écran
dédié : 📷 appareil photo du téléphone ➜ 📁 ton dossier (touche-le pour en changer), un grand
interrupteur, le nombre de photos rangées, les dernières photos rangées, et la liste des
autorisations Android avec un bouton **Autoriser** pour celles qui manquent.

Une fois activé, chaque nouvelle photo prise avec l'appli appareil photo du téléphone (dossier
`DCIM/Camera`) est rangée dans le dossier choisi, même quand l'appli est fermée, en général
quelques secondes après la photo et au plus tard dans les 15 minutes.

- Le compteur « N rangées » repart de zéro chaque fois que tu réactives l'option.
- Seules les photos prises **après** l'activation sont déplacées : les anciennes ne bougent pas.
- L'original n'est supprimé qu'une fois la copie terminée et vérifiée.
- Les **vidéos** sont déplacées aussi.
- Une **notification** indique combien de fichiers ont été déplacés.
- Sur Android 11 et plus, l'appli demande l'autorisation **« Accès à tous les fichiers »** :
  sans elle, Android demanderait une confirmation pour chaque photo à supprimer.
- Le dossier de destination ne peut pas être `DCIM/Camera` lui-même.

## Signature de l'APK (mises à jour sans désinstaller)

Le workflow signe l'APK avec une clé fixe si ces 4 secrets existent dans
Settings → Secrets and variables → Actions : `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`,
`KEY_ALIAS`, `KEY_PASSWORD`. Sinon il utilise une clé temporaire, différente à chaque build :
il faut alors désinstaller l'ancienne version avant d'installer la nouvelle.

## Récupérer l'APK

Chaque push déclenche le workflow GitHub Actions **Build APK**
(`.github/workflows/build-apk.yml`). Ouvre l'onglet **Actions** du dépôt, choisis la
dernière exécution et télécharge l'artefact **photos-apk** (fichier zip contenant l'APK).
Sur le téléphone, autorise l'installation depuis des sources inconnues puis ouvre l'APK.

## Compiler en local

```bash
./gradlew assembleDebug
```

Nécessite le SDK Android (Android Studio) et Java 17.
