# Kasumi

An Android camera with live film looks, manual exposure controls, and an on-device gallery.

**[Download Kasumi.apk](https://github.com/plox-sumit/Kasumi/releases/latest/download/Kasumi.apk)** · [All releases](https://github.com/plox-sumit/Kasumi/releases)

Requires Android 12 or later and OpenGL ES 3.0. Open the APK on your phone to install it. For updates, download the APK from the same link and choose **Update**. Keep your existing installation to preserve albums, imported LUTs, and preferences. Updates are manual.

## Shooting with Kasumi

- Preview 87 built-in 3D LUTs, import your own `.cube` files, or start with a preset.
- Adjust grain, haze, bloom, and colour. Try ASCII mode for a character-based image.
- Control exposure, white balance, and focus where the camera supports them.
- Shoot photos and video, organise albums, and share original files from the gallery.

Photos and videos are saved in `DCIM/Kasumi`. Album membership stays inside the app.

## Build

Use JDK 17, Android SDK platform 37.2, and the included Gradle wrapper. Set `ANDROID_HOME` or configure the SDK location in Android Studio.

```sh
./gradlew :app:assembleDebug
```

On Windows use `.\gradlew.bat :app:assembleDebug`. Local builds use the machine's Android debug key. A build signed with a different key cannot replace an installed public release.

## Publish an update

Public releases keep the original signing identity to support upgrades from the personal build. Keep a private backup of the original Android debug keystore. Never commit it or attach it to a release.

1. Increase `versionCode` and change `versionName` in [app/build.gradle.kts](app/build.gradle.kts). Keep `dev.kasumi.camera` as the application ID.
2. Test the change, commit it, and push the release commit with `git push origin HEAD:main`.
3. On the original signing machine, run `.\tools\release.ps1` in PowerShell with Git Credential Manager signed in to the repository owner's account.

The script builds the release, checks its certificate and version, then publishes a tagged GitHub Release with `Kasumi.apk` and its SHA-256 checksum. The download link above follows the latest published release.

## Credits

See [asset credits and licences](app/src/main/assets/CREDITS.md) for the LUTs, font, and upstream projects.
