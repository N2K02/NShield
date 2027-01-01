import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
val appVersion = (findProperty("appVersion") as String?) ?: "1.0"
require(Regex("""\d+\.\d""").matches(appVersion))
android {
    namespace = "dev.n2k02.nshield"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "dev.n2k02.nshield"
        minSdk = 26
        targetSdk = 37
        versionName = appVersion + ((findProperty("appVersionSuffix") as String?) ?: "")
        versionCode = (findProperty("appVersionCode") as String?)?.toIntOrNull() ?: 10
    }
    buildFeatures { compose = true; buildConfig = true }
    lint { baseline = file("lint-baseline.xml") }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
val themeVersion = "0.1.0-exp-bbf520932885"
val updaterVersion = "0.1.0-exp-11a68d0c2f74"
val networkcoreVersion = "0.1.0-exp-0da0bf8b156e"
val sharedHashes = mapOf(
    "theme" to "dcb9757972cdc9c35683446157456371b9269a3ceb307e1c4f830e2b3878b812",
    "updater" to "163ef0ec28efa79f458cea2901d2da613fb25ce2d61aad7d2fc956963621f698",
    "networkcore" to "274d5549e4918b3be87618b368bcd51a68c9b189e5e4a87ead7b5eaf1c52bcb7"
)
configurations.configureEach {
    resolutionStrategy.force("dev.n2k02:theme:$themeVersion", "dev.n2k02:updater:$updaterVersion", "dev.n2k02:networkcore:$networkcoreVersion")
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3:1.6.0-alpha03")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("dev.n2k02:theme:$themeVersion") { version { strictly(themeVersion) } }
    implementation("dev.n2k02:updater:$updaterVersion") { version { strictly(updaterVersion) } }
    implementation("dev.n2k02:networkcore:$networkcoreVersion") { version { strictly(networkcoreVersion) } }
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    testImplementation("junit:junit:4.13.2")
}
val verifySharedUpdaterVersion = tasks.register("verifySharedUpdaterVersion") {
    doLast {
        // Resolve the original published AAR (not a transformed Gradle cache output).
        for ((module, expected) in sharedHashes) {
            val version = when(module) { "theme" -> themeVersion; "updater" -> updaterVersion; "networkcore" -> networkcoreVersion; else -> error("Unexpected shared module") }
            val dependency = dependencies.create("dev.n2k02:$module:$version@aar")
            val original = configurations.detachedConfiguration(dependency).apply { isTransitive = false }.singleFile
            val digest = MessageDigest.getInstance("SHA-256")
            original.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            check(actual == expected) { "Shared $module original AAR SHA-256 mismatch: $actual" }
        }
        for (name in listOf("debugCompileClasspath", "debugRuntimeClasspath", "releaseCompileClasspath", "releaseRuntimeClasspath")) {
            val modules = configurations.getByName(name).incoming.resolutionResult.allComponents.mapNotNull { it.moduleVersion }
            val pins = modules.filter { it.group == "dev.n2k02" && it.name in setOf("theme", "updater", "networkcore") }.associate { it.name to it.version }
            check(pins == mapOf("theme" to themeVersion, "updater" to updaterVersion, "networkcore" to networkcoreVersion)) { "Shared library pins changed: " + pins }
            check(modules.filter { it.group == "androidx.compose.material3" && it.name in setOf("material3", "material3-android") }.all { it.version == "1.6.0-alpha03" })
        }
    }
}
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach { dependsOn(verifySharedUpdaterVersion) }
