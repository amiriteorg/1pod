# Releasing 1Pod for Android

1Pod for Android is offered as an APK on https://1pod.app/android, not on Google Play (owner's choice, 2026-12-04).

## The signing key

Every release is signed with one key. Android installs an update over the app only when both are signed with the same key, so **if the key is lost, nobody can update: they would have to uninstall 1Pod, losing their library, and install again.** Back it up.

- The key: `~/.android-signing/1pod/release.p12` on the owner's Mac (PKCS12, alias `1pod`, RSA 4096, made 2026-12-04, valid to 2126). It is outside the repository and must never enter it.
- Its password: in the Mac's Keychain, item "1Pod Android release key", account `release`. Keychain Access shows it under that name.
- Certificate SHA-256: `0F:36:12:6F:97:12:FF:FF:3E:E8:45:6D:AA:1D:38:18:BE:FC:BE:2B:19:6E:E3:7F:77:A5:83:D6:CA:A4:AE:CB`. This is public: it is on the download page so people can check a download, and `Scripts/release-android.sh` refuses any other.

Keep a copy of the `.p12` file and its password together somewhere safe off this Mac, such as a password manager.

## A release

1. Raise `versionCode` (by one) and `versionName` in `Android/app/build.gradle.kts`.
2. Run `Scripts/release-android.sh`. It runs the core and app tests, lint and the design check, builds the shrunk release, signs it with the key (reading the password from the Keychain), checks the signer and the signature scheme, checks with `Scripts/check-android-api-guards.py` that nothing an Android 10 phone runs touches a class it does not have, puts the APK at `Site/android/1Pod-<version>.apk` in place of the old one, and writes its size and SHA-256 into `Site/android.html`.
3. Run the launch test on the oldest and the newest Android the app supports, on the emulators 1Pod_Android10 (Android 10) and 1Pod_Pixel (Android 16): `cd Android && ANDROID_SERIAL=emulator-5560 ./gradlew :app:connectedDebugAndroidTest`, then the same with the Pixel's serial. Check the report says 1 test, not 0.
4. Install the signed file over the previous version on both, open it, and check the library is still there.
5. Commit and merge as usual, then deploy the site from the repository root: `CLOUDFLARE_ACCOUNT_ID=<id from wrangler whoami> npx wrangler@4 deploy`.
6. Check `https://1pod.app/android` and that the file there has the SHA-256 the page states.

Release history:

- 1.0 (versionCode 1), 2026-12-04. SHA-256 `1aa4ab28b55381a52794c2b580418474c7468bcea2086d76a2e8dfee34dd9595`, 18 MB. Built from the commit that added it to `Site/android/`.
- 1.0.1 (versionCode 2), 2026-12-04. 1.0 did not open on Android 10. Its theme asked for a display-cutout mode that came with Android 11, and once that was fixed, R8 had left a cast to the Android 13 shader class where Android 10 runs it. Both fixed, the second now caught by `check-android-api-guards.py`, and a launch test added. SHA-256 `311a0b12835cae7ab1e46a3d9a7f01546402101828c3fae0aff32a8902e45dcc`, 18 MB.
