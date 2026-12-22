# Photos

Application Android simple qui prend des photos et les enregistre directement dans
**`Pictures/MesPhotos`** sur le téléphone (`/storage/emulated/0/Pictures/MesPhotos`).

## Appareil photo

- Le bouton rond en bas au centre prend la photo, avec le bruit de déclencheur habituel.
  Les **boutons de volume** font la même chose.
- **Toucher l'aperçu** fait la mise au point et règle la lumière à cet endroit (un cercle s'affiche).
- **Zoom** : pince l'aperçu avec deux doigts.
- En haut à droite : **retardateur** (désactivé → 3 s → 10 s ; rappuie sur le bouton photo pour
  annuler), **flash** (auto → activé → désactivé ; pas de flash en mode Nuit), **caméra avant / arrière**
  et le menu **⋮**.
- Menu ⋮ : **Grille** (règle des tiers) et **Format** 4:3, 16:9 ou 1:1 (la photo est cadrée
  exactement comme l'aperçu).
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

Menu **⋮** → **Choisir le dossier** ouvre la liste **Mes dossiers** :

- touche un dossier pour y enregistrer les photos (il est marqué ★) ;
- **+ Nouveau dossier** : tape un nom, le dossier est créé dans `Pictures` et devient le dossier en cours ;
- **Autre dossier…** : choisis n'importe quel dossier du téléphone ou de la carte SD ;
- la corbeille 🗑 supprime un dossier de la liste. L'appli demande alors si tu veux
  **aussi effacer les photos** qu'il contient, ou **seulement l'enlever de la liste**
  (les photos restent alors sur le téléphone). Sur Android 11 et plus, si certaines photos
  viennent d'une autre appli, Android demande une confirmation de plus.

Il faut garder au moins un dossier dans la liste. Par défaut : `Pictures/MesPhotos`.

## Galerie par dossier

Le menu **⋮** → **Galerie** affiche la liste des dossiers du téléphone qui contiennent des
photos, avec une miniature et le nombre de photos. Le dossier de destination est en tête
de liste (★). Appuie sur un dossier pour voir uniquement ses photos, puis sur une photo
pour l'afficher en plein écran : glisse à gauche ou à droite pour passer aux autres photos
du même dossier.

En plein écran : **pince ou touche deux fois** pour zoomer, et les boutons en haut pour
**partager** ou **supprimer** la photo.

**Sélection** : appui long sur une photo de la grille, puis touche les autres. En haut :
**partager**, **déplacer ou copier** vers un de tes dossiers, **supprimer**.

**Corbeille** (Android 11 et plus) : les photos supprimées vont dans la corbeille et y restent
30 jours. Le bouton **Corbeille** en bas de la liste des dossiers permet de les **restaurer**
ou de les supprimer définitivement. Sur Android 10 et moins, la suppression est définitive.

La corbeille 🗑 à droite d'un dossier propose d'**effacer aussi ses photos**, ou de
**seulement l'enlever de la galerie** (il est alors masqué ; le bouton « Réafficher » en
bas de la liste le fait revenir).

## Déplacer automatiquement les photos de l'appareil photo

Active l'interrupteur **Déplacement auto** (en bas à droite). Ensuite, chaque
nouvelle photo prise avec l'appli appareil photo du téléphone (dossier `DCIM/Camera`)
est déplacée dans le dossier choisi, même quand l'appli est fermée. Le déplacement se
fait en général quelques secondes après la photo, et au plus tard dans les 15 minutes.

- Le compteur « N déplacées » repart de zéro chaque fois que tu réactives l'option.
- Seules les photos prises **après** l'activation sont déplacées : les anciennes ne bougent pas.
- L'original n'est supprimé qu'une fois la copie terminée et vérifiée.
- Les **vidéos** sont déplacées aussi.
- Menu ⋮ → **Dossier surveillé** : choisis le dossier à surveiller (par défaut `DCIM/Camera`,
  ou par exemple les captures d'écran).
- Une **notification** indique combien de fichiers ont été déplacés.
- Sur Android 11 et plus, l'appli demande l'autorisation **« Accès à tous les fichiers »** :
  sans elle, Android demanderait une confirmation pour chaque photo à supprimer.
- Le dossier de destination ne peut pas être le dossier surveillé lui-même.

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
