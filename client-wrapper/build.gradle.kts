import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.jar.JarEntry
import java.util.jar.JarInputStream
import java.util.jar.JarOutputStream

plugins {
    `java-library`
}

val modId = property("mod_id") as String
val wrapperModId = property("wrapper_mod_id") as String
val modName = property("mod_name") as String
val modLicense = property("mod_license") as String
val minLoaderVersion = property("min_loader_version") as String

version = rootProject.property("mod_version") as String

base {
    archivesName.set("$modId-client")
}

val clientVersionPaths = listOf(":client:26.1.2", ":client:26.2", ":client:26.3")
clientVersionPaths.forEach { evaluationDependsOn(it) }

val clientVersionProjects = clientVersionPaths.map { project(it) }
val clientJarTasks = clientVersionProjects.map { it.tasks.named<Jar>("jar") }

fun rewriteJar(jarFile: File, transformer: (String, Boolean, ByteArray) -> ByteArray?) {
    val tmpFile = File(jarFile.parentFile, "${jarFile.name}.tmp")
    val seenEntries = HashSet<String>()

    JarInputStream(jarFile.inputStream().buffered()).use { input ->
        JarOutputStream(tmpFile.outputStream().buffered()).use { output ->
            var entry = input.nextJarEntry
            while (entry != null) {
                val entryName = entry.name
                if (seenEntries.add(entryName)) {
                    val bytes = if (entry.isDirectory) {
                        ByteArray(0)
                    } else {
                        val buffer = ByteArrayOutputStream()
                        input.copyTo(buffer)
                        buffer.toByteArray()
                    }
                    val transformed = transformer(entryName, entry.isDirectory, bytes)
                    if (transformed != null) {
                        val newEntry = JarEntry(entryName)
                        if (entry.time >= 0) {
                            newEntry.time = entry.time
                        }
                        output.putNextEntry(newEntry)
                        if (!entry.isDirectory) {
                            output.write(transformed)
                        }
                        output.closeEntry()
                    }
                }
                input.closeEntry()
                entry = input.nextJarEntry
            }
        }
    }

    tmpFile.copyTo(jarFile, overwrite = true)
    tmpFile.delete()
}

fun collectNestedLibs(jarFile: File): Set<String> {
    val libs = LinkedHashSet<String>()
    JarInputStream(jarFile.inputStream().buffered()).use { input ->
        var entry = input.nextJarEntry
        while (entry != null) {
            if (!entry.isDirectory && entry.name.startsWith("META-INF/jars/") && entry.name.endsWith(".jar")) {
                libs.add(File(entry.name).name)
            }
            input.closeEntry()
            entry = input.nextJarEntry
        }
    }
    return libs
}

fun extractNestedLib(jarFile: File, libName: String, targetFile: File): Boolean {
    JarInputStream(jarFile.inputStream().buffered()).use { input ->
        var entry = input.nextJarEntry
        while (entry != null) {
            if (!entry.isDirectory && entry.name.startsWith("META-INF/jars/") && File(entry.name).name == libName) {
                targetFile.parentFile.mkdirs()
                targetFile.outputStream().buffered().use { output ->
                    input.copyTo(output)
                }
                input.closeEntry()
                return true
            }
            input.closeEntry()
            entry = input.nextJarEntry
        }
    }
    return false
}

fun removeNestedLibsFromJar(jarFile: File, libNamesToRemove: Set<String>) {
    if (libNamesToRemove.isEmpty()) {
        return
    }
    rewriteJar(jarFile) { entryName, _, bytes ->
        if (entryName.startsWith("META-INF/jars/") && entryName.endsWith(".jar") && File(entryName).name in libNamesToRemove) {
            null
        } else if (entryName == "fabric.mod.json") {
            @Suppress("UNCHECKED_CAST")
            val jsonContent = JsonSlurper().parseText(String(bytes, Charsets.UTF_8)) as MutableMap<String, Any>
            @Suppress("UNCHECKED_CAST")
            val jars = jsonContent["jars"] as? List<Map<String, String>>
            if (jars != null) {
                val filteredJars = jars.filterNot { jar ->
                    val file = jar["file"]
                    file != null && File(file).name in libNamesToRemove
                }
                if (filteredJars.isEmpty()) {
                    jsonContent.remove("jars")
                } else {
                    jsonContent["jars"] = filteredJars
                }
                JsonOutput.prettyPrint(JsonOutput.toJson(jsonContent)).toByteArray(Charsets.UTF_8)
            } else {
                bytes
            }
        } else {
            bytes
        }
    }
}

val nestedRootDir = layout.buildDirectory.dir("tmp/nested")
val nestedJarsDir = layout.buildDirectory.dir("tmp/nested/META-INF/jars")

val prepareNestedJars by tasks.registering {
    description = "Collects all client version JARs and hoists common nested JARs."
    outputs.upToDateWhen { false }
    dependsOn(clientJarTasks)

    doLast {
        val jarsDirFile = nestedJarsDir.get().asFile
        delete(nestedRootDir)
        jarsDirFile.mkdirs()

        val copiedClientJars = clientJarTasks.map { jarTaskProvider ->
            val srcJar = jarTaskProvider.get().archiveFile.get().asFile
            val dstJar = File(jarsDirFile, srcJar.name)
            srcJar.copyTo(dstJar, overwrite = true)
            dstJar
        }

        val commonNestedLibs = copiedClientJars
            .map { collectNestedLibs(it) }
            .reduceOrNull { acc, libs -> acc.intersect(libs).toCollection(LinkedHashSet()) }
            .orEmpty()

        commonNestedLibs.forEach { libName ->
            val hoistedTarget = File(jarsDirFile, libName)
            if (!hoistedTarget.exists()) {
                extractNestedLib(copiedClientJars.first(), libName, hoistedTarget)
            }
        }

        copiedClientJars.forEach { jarFile ->
            removeNestedLibsFromJar(jarFile, commonNestedLibs)
        }
    }
}

tasks.processResources {
    outputs.upToDateWhen { false }
    dependsOn(prepareNestedJars)

    val expandProps = mapOf(
        "version" to project.version.toString(),
        "mod_id" to modId,
        "wrapper_mod_id" to wrapperModId,
        "mod_name" to modName,
        "mod_license" to modLicense,
        "min_loader_version" to minLoaderVersion
    )
    inputs.properties(expandProps)
    filesMatching("fabric.mod.json") {
        expand(expandProps)
    }

    from(rootProject.file("client/src/main/resources/assets/$modId/icon.png")) {
        into("assets/$wrapperModId")
    }

    doLast {
        val jarsDirFile = nestedJarsDir.get().asFile
        val jarEntries = jarsDirFile.listFiles { f -> f.isFile && f.name.endsWith(".jar") }
            ?.sortedBy { it.name }
            ?.map { mapOf("file" to "META-INF/jars/${it.name}") }
            .orEmpty()

        val mcRanges = clientVersionProjects.mapNotNull { proj ->
            (proj.findProperty("minecraft_dependency") as? String)?.trim()?.takeIf { it.isNotEmpty() }
        }

        val jsonFile = layout.buildDirectory.file("resources/main/fabric.mod.json").get().asFile
        @Suppress("UNCHECKED_CAST")
        val jsonContent = JsonSlurper().parse(jsonFile) as MutableMap<String, Any>
        jsonContent["jars"] = jarEntries
        @Suppress("UNCHECKED_CAST")
        val depends = jsonContent["depends"] as MutableMap<String, Any>
        depends["minecraft"] = mcRanges

        jsonFile.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(jsonContent)), Charsets.UTF_8)
    }
}

tasks.named<Jar>("jar") {
    outputs.upToDateWhen { false }
    dependsOn(prepareNestedJars)
    from(nestedRootDir)
    val archiveBase = base.archivesName.get()
    from(rootProject.file("LICENSE")) {
        rename { "${it}_$archiveBase" }
    }
}
