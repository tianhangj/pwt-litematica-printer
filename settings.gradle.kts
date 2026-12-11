pluginManagement {
    repositories {
        maven {
            name = "Fabric"
            url = uri("https://maven.fabricmc.net/")
        }
        maven {
            name = "JitPack"
            url = uri("https://jitpack.io")
        }
        mavenCentral()
        gradlePluginPortal()
    }
    resolutionStrategy {
        eachPlugin {
            when (requested.id.id) {
                "com.replaymod.preprocess", "com.replaymod.preprocess-root" -> {
                    useModule("com.github.Fallen-Breath:preprocessor:${requested.version}")
                }
            }
        }
    }
}

rootProject.name = "pwt-litematica-printer"

include(":common", ":server", ":client", ":client-wrapper")

val clientVersions = listOf("26.1.2", "26.2", "26.3")
for (mc in clientVersions) {
    include(":client:$mc")
    project(":client:$mc").apply {
        projectDir = file("client/versions/$mc")
        buildFileName = "../../build.client.gradle.kts"
    }
}
