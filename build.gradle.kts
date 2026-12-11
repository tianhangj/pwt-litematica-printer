plugins {
    base
    id("net.fabricmc.fabric-loom") version "1.19.7" apply false
    id("com.replaymod.preprocess") version "c5abb4fb12" apply false
    id("com.replaymod.preprocess-root") version "c5abb4fb12" apply false
}

val modVersion = property("mod_version") as String
val versionMatch = Regex("^(\\d+)\\.(\\d+)\\.(\\d+)$").matchEntire(modVersion)
    ?: throw GradleException("mod_version must follow MAJOR.MINOR.PATCH format, got: '$modVersion'")
val modVersionMajor = versionMatch.groupValues[1].toInt()
val modVersionMinor = versionMatch.groupValues[2].toInt()
val modVersionPatch = versionMatch.groupValues[3].toInt()
val serverModVersion = "$modVersionMajor.$modVersionMinor"

extra["modVersionMajor"] = modVersionMajor
extra["modVersionMinor"] = modVersionMinor
extra["modVersionPatch"] = modVersionPatch
extra["serverModVersion"] = serverModVersion

subprojects {
    group = rootProject.property("maven_group") as String
    version = rootProject.property("mod_version") as String
}

evaluationDependsOn(":server")
evaluationDependsOn(":client-wrapper")

val packageRelease by tasks.registering(Sync::class) {
    group = "build"
    description = "Collects the standalone 26.1.2 server JAR and universal multi-version client JAR into build/libs."
    val serverJar = project(":server").tasks.named<Jar>("jar")
    val clientWrapperJar = project(":client-wrapper").tasks.named<Jar>("jar")
    dependsOn(serverJar, clientWrapperJar)

    from(serverJar.map { it.archiveFile })
    from(clientWrapperJar.map { it.archiveFile })
    into(layout.buildDirectory.dir("libs"))
}

tasks.named("assemble") {
    dependsOn(packageRelease)
}
