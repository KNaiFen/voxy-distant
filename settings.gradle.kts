pluginManagement {
    repositories {
        gradlePluginPortal()
        maven("https://maven.neoforged.net/releases")
        maven("https://maven.kikugie.dev/releases")
    }
}

plugins { id("dev.kikugie.stonecutter") version "0.9.4" }

rootProject.name = "voxy-distant"
include("railways-compat")
stonecutter {
    shared { vcsVersion = "1.21.1-neoforge" }
    create(rootProject) {
        version("1.20.1-forge", "1.20.1").buildscript = "build.forge.gradle.kts"
        version("1.21.1-neoforge", "1.21.1").buildscript = "build.neoforge.gradle.kts"
    }
    create("railways-compat") {
        version("1.20.1-forge", "1.20.1").buildscript = "../build.forge.gradle.kts"
        version("1.21.1-neoforge", "1.21.1").buildscript = "../build.neoforge.gradle.kts"
    }
}
