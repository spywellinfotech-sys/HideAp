# Photo Hider

Android app (Kotlin / Compose). Photos chunkar hide karo: PIN lock, photos app ke private storage me
AES-256-GCM (Android Keystore) se encrypted rehti hain, original gallery se hata di jati hai.
Unhide karne par `Pictures/PhotoHider` me wapas. Screenshot / recent-apps preview band (FLAG_SECURE),
app background me jate hi lock.

`version.properties` is the version source; APK is `PhotoHider-v<VERSION_NAME>.apk`, tag `photo-hider-v<VERSION_NAME>`.
Signing: `signing/photo-hider.jks` (fixed key, do not change). Package id: `com.spywell.photohider`.
