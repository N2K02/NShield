plugins { id("com.android.application") }
android {
    namespace = "dev.n2k02.nshield.probe"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { applicationId = "dev.n2k02.nshield.probe"; minSdk = 26; targetSdk = 37; versionCode = 1; versionName = "1" }
}
