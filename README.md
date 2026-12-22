# Photos

Application Android simple qui prend des photos et les enregistre directement dans
**`Pictures/MesPhotos`** sur le téléphone (`/storage/emulated/0/Pictures/MesPhotos`).

## Appareil photo

- Le bouton rond en bas au centre prend la photo.
- Le bouton en bas à gauche passe de la caméra arrière à la caméra avant, et inversement.
- Au-dessus du bouton photo, une barre propose **Normal**, **Portrait**, **Nuit** et **HDR**
  (CameraX Extensions). Seuls les modes que le téléphone accepte pour la caméra en cours
  sont affichés ; si le téléphone n'en accepte aucun, la barre n'apparaît pas.
- La caméra et le mode choisis sont gardés pour la prochaine fois.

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
