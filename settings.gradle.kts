pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google(); mavenCentral()
        val token = providers.environmentVariable("N2K02_PACKAGES_TOKEN").orNull
        require(!token.isNullOrBlank()) { "N2K02_PACKAGES_TOKEN is required" }
        listOf("n2k02theme" to "theme", "n2k02updater" to "updater").forEach { (repo, artifact) ->
            maven {
                url = uri("https://maven.pkg.github.com/N2K02/" + repo)
                credentials { username = providers.environmentVariable("N2K02_PACKAGES_USER").orNull ?: "N2K02"; password = token }
                content { includeModule("dev.n2k02", artifact) }
            }
        }
    }
}
rootProject.name = "NShield"
include(":app")

/* Bonding is deliberately not in the standard signed APK until the separate
   source-pinned integration and the user-controlled relay are validated. */
if (providers.gradleProperty("nshieldBonding").orNull == "true") {
    val sdk = file("third_party/mqvpn/android")
    require(sdk.resolve("settings.gradle.kts").isFile) { "Run scripts/prepare-bonding-sdk.sh first" }
    includeBuild(sdk) {
        dependencySubstitution {
            substitute(module("com.mqvpn:sdk-core")).using(project(":sdk-core"))
        }
    }
}
