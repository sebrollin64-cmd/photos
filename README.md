# Photos

Application Android simple qui prend des photos et les enregistre directement dans
**`Pictures/MesPhotos`** sur le téléphone (`/storage/emulated/0/Pictures/MesPhotos`).

## Changer le dossier

Appuie sur **📁 Choisir le dossier** en haut de l'écran et sélectionne (ou crée) le
dossier voulu, y compris sur une carte SD. Le choix est mémorisé : toutes les photos
suivantes y sont enregistrées, même après avoir fermé l'appli ou redémarré le téléphone.

Tant qu'aucun dossier n'a été choisi, les photos vont dans `Pictures/MesPhotos`
(constante `FOLDER_NAME` dans `app/src/main/java/com/example/photos/MainActivity.kt`).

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
