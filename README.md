# Photos

Application Android simple qui prend des photos et les enregistre directement dans
**`Pictures/MesPhotos`** sur le téléphone (`/storage/emulated/0/Pictures/MesPhotos`).

## Changer le dossier

Ouvre le menu **⋮** en haut à droite, puis **Choisir le dossier**, et sélectionne (ou crée) le
dossier voulu, y compris sur une carte SD. Le choix est mémorisé : toutes les photos
suivantes y sont enregistrées, même après avoir fermé l'appli ou redémarré le téléphone.

Tant qu'aucun dossier n'a été choisi, les photos vont dans `Pictures/MesPhotos`
(constante `FOLDER_NAME` dans `app/src/main/java/com/example/photos/MainActivity.kt`).

## Galerie par dossier

Le menu **⋮** → **Galerie** affiche la liste des dossiers du téléphone qui contiennent des
photos, avec une miniature et le nombre de photos. Le dossier de destination est en tête
de liste (★). Appuie sur un dossier pour voir uniquement ses photos, puis sur une photo
pour l'afficher en plein écran : glisse à gauche ou à droite pour passer aux autres photos
du même dossier.

## Déplacer automatiquement les photos de l'appareil photo

Active l'interrupteur **Déplacement auto** (en bas à droite). Ensuite, chaque
nouvelle photo prise avec l'appli appareil photo du téléphone (dossier `DCIM/Camera`)
est déplacée dans le dossier choisi, même quand l'appli est fermée. Le déplacement se
fait en général quelques secondes après la photo, et au plus tard dans les 15 minutes.

- Seules les photos prises **après** l'activation sont déplacées : les anciennes ne bougent pas.
- L'original n'est supprimé qu'une fois la copie terminée et vérifiée.
- Les vidéos ne sont pas déplacées.
- Sur Android 11 et plus, l'appli demande l'autorisation **« Accès à tous les fichiers »** :
  sans elle, Android demanderait une confirmation pour chaque photo à supprimer.
- Le dossier de destination ne peut pas être `DCIM/Camera` lui-même.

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
