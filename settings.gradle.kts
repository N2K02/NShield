pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google(); mavenCentral()
        val token = providers.environmentVariable("N2K02_PACKAGES_TOKEN").orNull
        require(!token.isNullOrBlank()) { "N2K02_PACKAGES_TOKEN is required" }
        listOf("n2k02theme" to "theme", "n2k02updater" to "updater", "n2k02NetworkCore" to "networkcore").forEach { (repo, artifact) ->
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

include(":nativeprobe")
