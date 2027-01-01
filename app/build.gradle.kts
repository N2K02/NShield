plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
val bonding = providers.gradleProperty("nshieldBonding").orNull == "true"
val appVersion = (findProperty("appVersion") as String?) ?: "1.0"
require(Regex("""\d+\.\d""").matches(appVersion))
android {
    namespace = "dev.n2k02.nshield"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "dev.n2k02.nshield"
        minSdk = 26
        targetSdk = 37
        if (bonding) ndk { abiFilters += "arm64-v8a" }
        versionName = appVersion + ((findProperty("appVersionSuffix") as String?) ?: "")
        versionCode = (findProperty("appVersionCode") as String?)?.toIntOrNull() ?: 10
    }
    sourceSets.getByName("main").java.srcDir(if (bonding) "src/bonding/java" else "src/nativeOnly/java")
    if (bonding) {
        sourceSets.getByName("main").assets.srcDir("src/bonding/assets")
        sourceSets.getByName("debug").manifest.srcFile("src/bonding/AndroidManifest.xml")
        sourceSets.getByName("release").manifest.srcFile("src/bonding/AndroidManifest.xml")
        ndkVersion = "30.0.16248370"
    }
    buildFeatures { compose = true; buildConfig = true }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
dependencies {
    if (bonding) implementation("com.mqvpn:sdk-core:0.25.0")
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3:1.6.0-alpha03")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("dev.n2k02:theme:0.1.21")
    implementation("dev.n2k02:updater:0.1.52")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    testImplementation("junit:junit:4.13.2")
}
val verifySharedUpdaterVersion = tasks.register("verifySharedUpdaterVersion") {
    doLast {
        for (name in listOf("debugCompileClasspath", "debugRuntimeClasspath", "releaseCompileClasspath", "releaseRuntimeClasspath")) {
            val modules = configurations.getByName(name).incoming.resolutionResult.allComponents.mapNotNull { it.moduleVersion }
            val pins = modules.filter { it.group == "dev.n2k02" && it.name in setOf("theme", "updater") }.associate { it.name to it.version }
            check(pins == mapOf("theme" to "0.1.21", "updater" to "0.1.52")) { "Shared library pins changed: " + pins }
            check(modules.filter { it.group == "androidx.compose.material3" && it.name in setOf("material3", "material3-android") }.all { it.version == "1.6.0-alpha03" })
        }
    }
}
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach { dependsOn(verifySharedUpdaterVersion) }
