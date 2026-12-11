plugins {
    id("net.fabricmc.fabric-loom")
}

val serverMcVersion = property("server_minecraft_version") as String
val serverModVersion = rootProject.extra["serverModVersion"] as String
version = "$serverModVersion+mc$serverMcVersion"

base {
    archivesName.set(property("server_mod_id") as String)
}

val enableDevQuickShulker = findProperty("devQuickShulker")?.toString()?.toBooleanStrictOrNull() ?: true
val enableDevVia = findProperty("devVia")?.toString()?.toBooleanStrictOrNull() ?: true
val extraServerJvmArgs = findProperty("serverJvmArgs")?.toString()?.trim()
    ?.split(Regex("\\s+"))?.filter { it.isNotEmpty() }.orEmpty()

sourceSets {
    main {
        java.srcDir(rootProject.file("common-mc/src/main/java"))
    }
}

repositories {
    mavenCentral()
    maven("https://maven.fabricmc.net/") {
        name = "Fabric"
    }
    exclusiveContent {
        forRepository {
            maven("https://maven.moranpcy.com/releases") {
                name = "QuickShulker"
            }
        }
        filter {
            includeGroupAndSubgroups("net.kyrptonaught")
        }
    }
    exclusiveContent {
        forRepository {
            maven("https://api.modrinth.com/maven") {
                name = "Modrinth"
            }
        }
        filter {
            includeGroupAndSubgroups("maven.modrinth")
        }
    }
    exclusiveContent {
        forRepository {
            maven("https://jitpack.io") {
                name = "JitPack"
            }
        }
        filter {
            includeGroup("com.github.Towdium")
        }
    }
}

dependencies {
    minecraft("com.mojang:minecraft:${property("server_minecraft_version")}")
    implementation("net.fabricmc:fabric-loader:${property("loader_version")}")
    implementation("net.fabricmc.fabric-api:fabric-api:${property("server_fabric_api_version")}")

    implementation(project(":common"))
    include(project(":common"))

    implementation("me.lucko:fabric-permissions-api:${property("fabric_permissions_api_version")}")
    include("me.lucko:fabric-permissions-api:${property("fabric_permissions_api_version")}")

    val quickshulkerDep = "net.kyrptonaught:quickshulker:${property("server_quickshulker_version")}"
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

    if (enableDevVia) {
        localRuntime("maven.modrinth:viafabric:${property("dev_viafabric_version")}")
        localRuntime("maven.modrinth:viaversion:${property("dev_viaversion_version")}")
    }

    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

loom {
    runs {
        named("server") {
            ideConfigGenerated(true)
            val vmArgList = mutableListOf("-Dmixin.debug.export=true")
            vmArgList += extraServerJvmArgs
            vmArgs(vmArgList)
            programArgs("--nogui")
            runDir = "../run/server"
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

tasks.test {
    useJUnitPlatform()
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
}

tasks.processResources {
    val expandProps = mapOf(
        "version" to project.version.toString(),
        "server_mod_id" to (project.property("server_mod_id") as String),
        "mod_name" to (project.property("mod_name") as String),
        "mod_license" to (project.property("mod_license") as String),
        "loader_version" to (project.property("loader_version") as String),
        "min_loader_version" to (project.property("min_loader_version") as String),
        "server_minecraft_version" to (project.property("server_minecraft_version") as String)
    )
    inputs.properties(expandProps)
    filesMatching("fabric.mod.json") {
        expand(expandProps)
    }
}
