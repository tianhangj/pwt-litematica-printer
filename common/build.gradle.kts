plugins {
    `java-library`
}

base {
    archivesName.set(property("common_mod_id") as String)
}

repositories {
    mavenCentral()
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
    implementation("com.github.Towdium:PinIn:${property("pinin_version")}")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
    withSourcesJar()
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
}

tasks.processResources {
    val expandProps = mapOf(
        "version" to project.version.toString(),
        "mod_id" to (project.property("mod_id") as String),
        "common_mod_id" to (project.property("common_mod_id") as String),
        "mod_license" to (project.property("mod_license") as String)
    )
    inputs.properties(expandProps)
    filesMatching("fabric.mod.json") {
        expand(expandProps)
    }
}

tasks.test {
    useJUnitPlatform()
    systemProperty("pwt.mod_version", rootProject.property("mod_version") as String)
    systemProperty("pwt.mod_version_minor", rootProject.extra["modVersionMinor"].toString())
}
