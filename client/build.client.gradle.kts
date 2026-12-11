plugins {
    id("net.fabricmc.fabric-loom")
    id("com.replaymod.preprocess")
}

val mcVersion = property("minecraft_version") as String
val loaderVersion = property("loader_version") as String
val fabricApiVersion = property("fabric_api_version") as String
val malilibArtifact = property("malilib_artifact") as String
val malilibVersion = property("malilib_version") as String
val litematicaArtifact = property("litematica_artifact") as String
val litematicaVersion = property("litematica_version") as String
val quickshulkerVersion = property("quickshulker_version") as String
val modmenuVersion = property("modmenu_version") as String
val devUsername = property("dev_username") as String

val enableDevQuickShulker = findProperty("devQuickShulker")?.toString()?.toBooleanStrictOrNull() ?: true
val quickPlayServer = findProperty("quickPlayServer")?.toString()?.trim()?.takeIf { it.isNotEmpty() }
val extraClientJvmArgs = findProperty("clientJvmArgs")?.toString()?.trim()
    ?.split(Regex("\\s+"))?.filter { it.isNotEmpty() }.orEmpty()

if (mcVersion == "26.1.2") {
    sourceSets.main.get().java.srcDir(rootProject.file("common-mc/src/main/java"))
}

val malilibDep = "fi.dy.masa.malilib:$malilibArtifact:$malilibVersion"
val litematicaDep = "fi.dy.masa.litematica:$litematicaArtifact:$litematicaVersion"

version = "${rootProject.property("mod_version")}+mc$mcVersion"

base {
    archivesName.set("${property("mod_id")}-client")
}

repositories {
    mavenCentral()
    fun strictMaven(url: String, vararg groups: String) = exclusiveContent {
        forRepository { maven(url) }
        filter {
            groups.forEach {
                includeGroupAndSubgroups(it)
            }
        }
    }
    maven("https://maven.fabricmc.net/") { name = "Fabric" }
    strictMaven("https://masa.dy.fi/maven/sakura-ryoko", "fi.dy.masa")
    strictMaven("https://maven.moranpcy.com/releases", "net.kyrptonaught")
    strictMaven("https://maven.fallenbreath.me/releases", "me.fallenbreath")
    strictMaven("https://api.modrinth.com/maven", "maven.modrinth")
    strictMaven("https://maven.terraformersmc.com/releases", "com.terraformersmc")
    strictMaven("https://jitpack.io", "com.github.Towdium")
}

configurations.all {
    resolutionStrategy {
        dependencySubstitution {
            substitute(module("com.github.sakura-ryoko:malilib"))
                .using(module(malilibDep))
                .because("Use configured MaLiLib artifact for $mcVersion")
            substitute(module("com.github.sakura-ryoko:litematica"))
                .using(module(litematicaDep))
                .because("Use configured Litematica artifact for $mcVersion")
            substitute(module("maven.modrinth:malilib"))
                .using(module(malilibDep))
            substitute(module("maven.modrinth:litematica"))
                .using(module(litematicaDep))
        }
        force("net.fabricmc:fabric-loader:$loaderVersion")
        force(malilibDep)
        force(litematicaDep)
    }
}

dependencies {
    minecraft("com.mojang:minecraft:$mcVersion")
    implementation("net.fabricmc:fabric-loader:$loaderVersion")
    implementation("net.fabricmc.fabric-api:fabric-api:$fabricApiVersion")

    implementation(project(":common"))
    include(project(":common"))
    include("com.github.Towdium:PinIn:${property("pinin_version")}")

    implementation(malilibDep)
    implementation(litematicaDep)
    compileOnly("maven.modrinth:modmenu:$modmenuVersion") {
        isTransitive = false
    }

    val quickshulkerDep = "net.kyrptonaught:quickshulker:$quickshulkerVersion"
    compileOnly(quickshulkerDep) {
        exclude(group = "com.terraformersmc", module = "modmenu")
        exclude(group = "net.fabricmc.fabric-api")
        exclude(group = "net.fabricmc", module = "fabric-loader")
        exclude(group = "me.fallenbreath", module = "conditional-mixin-fabric")
    }
    if (enableDevQuickShulker) {
        localRuntime(quickshulkerDep) {
            exclude(group = "com.terraformersmc", module = "modmenu")
            exclude(group = "net.fabricmc.fabric-api")
            exclude(group = "net.fabricmc", module = "fabric-loader")
            exclude(group = "me.fallenbreath", module = "conditional-mixin-fabric")
        }
    }

    if (mcVersion == "26.1.2") {
        include(project(":server"))
    }
}

loom {
    runs {
        named("client") {
            ideConfigGenerated(true)
            val vmArgList = mutableListOf("-Dmixin.debug.export=true")
            vmArgList += extraClientJvmArgs
            vmArgs(vmArgList)
            val args = mutableListOf(
                "--width", "960",
                "--height", "540",
                "--username", devUsername
            )
            if (quickPlayServer != null) {
                args += listOf("--quickPlayMultiplayer", quickPlayServer)
            }
            programArgs(args)
            runDir = "../../../run/client-$mcVersion"
        }
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
    withSourcesJar()
}

tasks.withType<Jar>().configureEach {
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}

tasks.named<Jar>("jar") {
    val archiveBase = base.archivesName.get()
    from(rootProject.file("LICENSE")) {
        rename { "${it}_$archiveBase" }
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
}

tasks.processResources {
    val expandProps = mapOf(
        "version" to project.version.toString(),
        "mod_id" to (project.property("mod_id") as String),
        "wrapper_mod_id" to (project.property("wrapper_mod_id") as String),
        "mod_name" to (project.property("mod_name") as String),
        "mod_license" to (project.property("mod_license") as String),
        "loader_version" to loaderVersion,
        "min_loader_version" to (project.property("min_loader_version") as String),
        "minecraft_dependency" to (project.property("minecraft_dependency") as String),
        "malilib_version" to malilibVersion,
        "litematica_version" to litematicaVersion
    )
    inputs.properties(expandProps)
    filesMatching("fabric.mod.json") {
        expand(expandProps)
    }
}
