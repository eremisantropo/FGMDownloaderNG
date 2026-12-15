pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    val junitMirror = providers.gradleProperty("fgmJUnitMirror").orNull == "true"
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven("https://maven.mozilla.org/maven2/")
        google()
        if (junitMirror) {
            exclusiveContent {
                forRepository { maven("https://maven-central.storage-download.googleapis.com/maven2/") }
                filter {
                    includeGroup("junit")
                    includeGroup("org.hamcrest")
                }
            }
        }
        mavenCentral()
    }
}
rootProject.name = "FGMDownloaderNG"
include(":app")
