import java.awt.Image
import java.awt.Rectangle
import java.awt.image.BufferedImage
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import javax.xml.parsers.DocumentBuilderFactory
import org.objectweb.asm.ClassReader

buildscript {
    repositories { mavenCentral() }
    dependencies { classpath("org.ow2.asm:asm:9.11.1") }
}

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    application
}

@CacheableTask
abstract class GenerateDesktopStrings : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val uiSources: ConfigurableFileCollection

    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val stringResources: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    // Keep escapes shared by Android and Kotlin. Quote literal dollars in format placeholders.
    private fun kotlinText(value: String): String = Regex("""\\.|[\\"$\r\n\t]""").replace(value) {
        when (val token = it.value) {
            "\\n", "\\t", "\\r", "\\\"", "\\\\" -> token
            "\\'", "\\@", "\\?" -> token.drop(1)
            "\n" -> "\\n"
            "\r" -> "\\r"
            "\t" -> "\\t"
            "\"", "$" -> "\\$token"
            else -> error("Unsupported Android string escape: $token")
        }
    }

    @TaskAction
    fun generate() {
        val reference = Regex("""\bR\.string\.([a-zA-Z_]\w*)""")
        val keys = uiSources.flatMap { file ->
            reference.findAll(file.readText()).map { it.groupValues[1] }
        }.toSortedSet()
        val parser = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }.newDocumentBuilder()
        val translations = mutableMapOf<String, MutableMap<String, String>>()
        for (file in stringResources) {
            val strings = translations.getOrPut(file.parentFile.name) { mutableMapOf() }
            val nodes = parser.parse(file).getElementsByTagName("string")
            for (index in 0 until nodes.length) {
                val node = nodes.item(index)
                val name = node.attributes.getNamedItem("name").nodeValue
                if (name !in keys) continue
                check(strings.put(name, node.textContent) == null) { "Duplicate R.string.$name in $file" }
            }
        }
        val defaults = translations["values"].orEmpty()
        val missing = keys - defaults.keys
        check(missing.isEmpty()) { "Missing default strings in shared or Windows resources: ${missing.joinToString()}" }
        fun translation(folder: String, key: String): String =
            translations[folder]?.get(key)?.let { "\"${kotlinText(it)}\"" } ?: "null"

        // Keep IDs stable when another label is added or translated. Never alias colliding keys.
        val ids = mutableMapOf<Int, String>()
        for (key in keys) {
            val id = key.hashCode() and Int.MAX_VALUE
            val previous = ids.put(id, key)
            check(previous == null && id != 0) { "Invalid R.string.$key ID $id (previous key: $previous)" }
        }
        // Keep each initializer below the JVM method-size limit as the resource set grows.
        val batches = keys.chunked(128)
        val output = outputDir.file("me/yummydroid/app/R.kt").get().asFile
        output.parentFile.mkdirs()
        output.writeText(buildString {
            appendLine("package me.yummydroid.app")
            appendLine("import me.yummydroid.app.ui.DesktopString")
            appendLine("internal object R {")
            appendLine("    object string {")
            for ((id, key) in ids) {
                appendLine("        const val $key: Int = $id")
            }
            appendLine("    }")
            appendLine("    val texts = buildMap<Int, DesktopString>(${keys.size}) {")
            for (index in batches.indices) appendLine("        addBatch$index()")
            appendLine("    }")
            for ((index, batch) in batches.withIndex()) {
                appendLine("    private fun MutableMap<Int, DesktopString>.addBatch$index() {")
                for (key in batch) {
                    val ru = kotlinText(defaults.getValue(key))
                    val en = translation("values-en", key)
                    val uk = translation("values-uk", key)
                    appendLine("        put(string.$key, DesktopString(\"$ru\", $en, $uk))")
                }
                appendLine("    }")
            }
            appendLine("}")
        })
    }
}

val generateDesktopStrings = tasks.register<GenerateDesktopStrings>("generateDesktopStrings") {
    for (root in listOf(rootProject.file("shared/ui"), file("src/main/kotlin"))) {
        uiSources.from(fileTree(root) { include("**/*.kt") })
    }
    for (root in listOf(rootProject.file("shared/resources"), file("src/main/res"))) {
        stringResources.from(fileTree(root) {
            include("values/*.xml", "values-en/*.xml", "values-uk/*.xml")
        })
    }
    outputDir.set(layout.buildDirectory.dir("generated/desktopStrings"))
}

// One Compose client and desktop window host. A target contributes only native services
// and distribution tasks. Windows is the only supported desktop target at present.
val desktopTarget = "windows"
val hostSources = layout.projectDirectory.dir("src/${desktopTarget}Main")
kotlin {
    jvmToolchain(21)
    sourceSets.test {
        kotlin.srcDir("src/${desktopTarget}Test/kotlin")
    }
    sourceSets.main {
        kotlin.srcDir(hostSources.dir("kotlin"))
        kotlin.srcDir(generateDesktopStrings)
    }
}

application { mainClass.set("me.yummydroid.app.ui.DesktopMainKt") }

dependencies {
    implementation("org.jetbrains.compose.material3:material3-desktop:1.13.0")
    implementation("org.jetbrains.compose.material:material-icons-extended-desktop:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    implementation("com.squareup.okhttp3:okhttp-tls:5.5.1")
    implementation("com.google.zxing:core:3.4.1")
    testImplementation(kotlin("test-junit"))
    testImplementation("com.squareup.okhttp3:mockwebserver:5.5.1")
    testImplementation("org.jetbrains.compose.ui:ui-test-junit4-desktop:1.13.0")
}

// Android's adaptive foreground has a large safe area. Frame the artwork once
// for both the AWT window and the Windows launcher, leaving the help logo intact.
val generateWindowIcon = tasks.register("generateWindowIcon") {
    val source = rootProject.file("shared/resources/drawable-nodpi/app_logo_foreground.png")
    val sizes = listOf(16, 20, 24, 28, 32, 36, 40, 48, 56, 64, 72, 80, 96, 128, 256)
    val output = layout.buildDirectory.dir("generated/window-icons")
    inputs.file(source)
    inputs.property("sizes", sizes)
    outputs.files(sizes.map { side -> output.map { it.file("$side.png") } })
    doLast {
        val image = ImageIO.read(source)
        // Ignore the almost transparent specks beyond the logo's outer ring.
        val bounds = Rectangle(-1, -1)
        for (y in 0 until image.height) for (x in 0 until image.width) {
            if (image.getRGB(x, y) ushr 24 >= 128) bounds.add(x, y)
        }
        check(!bounds.isEmpty) { "Empty app icon: $source" }
        val extent = maxOf(bounds.width, bounds.height) + 1
        val side = extent + 2 * maxOf(1, extent / 50)
        val icon = BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB)
        val graphics = icon.createGraphics()
        try {
            graphics.drawImage(image, (side - bounds.width - 1) / 2 - bounds.x, (side - bounds.height - 1) / 2 - bounds.y, null)
        } finally {
            graphics.dispose()
        }
        for (size in sizes) {
            val bitmap = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
            val painter = bitmap.createGraphics()
            try {
                painter.drawImage(icon.getScaledInstance(size, size, Image.SCALE_AREA_AVERAGING), 0, 0, null)
            } finally {
                painter.dispose()
            }
            check(ImageIO.write(bitmap, "png", output.get().file("$size.png").asFile))
        }
    }
}

tasks.processResources {
    from(generateWindowIcon) { into("window-icons") }
    from(rootProject.file("shared/resources/drawable-nodpi")) { include("app_logo_foreground.png") }
}

// Compose supplies metadata-only redirects in addition to the AndroidX runtime.
// Only the AndroidX artifacts with these names contain executable classes.
configurations.configureEach {
    resolutionStrategy.dependencySubstitution {
        for (name in listOf("runtime", "runtime-saveable")) {
            substitute(module("org.jetbrains.compose.runtime:$name"))
                .using(module("androidx.compose.runtime:$name:1.13.0"))
        }
    }
}

@CacheableTask
abstract class PackageDesktopIcons : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val installedJars: ConfigurableFileCollection

    @get:OutputFile
    abstract val coreOutputJar: RegularFileProperty

    @get:OutputFile
    abstract val extendedOutputJar: RegularFileProperty

    // Kotlin icon getters compile to static method calls. Read their owner classes
    // from CONSTANT_Class entries, including subpackages such as automirrored.
    private fun collectIcons(jar: ZipFile, entry: ZipEntry, pending: ArrayDeque<String>) {
        val reader = jar.getInputStream(entry).use { ClassReader(it) }
        val buffer = CharArray(reader.maxStringLength)
        for (index in 1 until reader.itemCount) {
            val offset = reader.getItem(index)
            if (offset == 0 || reader.readByte(offset - 1) != 7) continue
            val name = reader.readUTF8(offset, buffer)
            if (name.startsWith("androidx/compose/material/icons/")) pending.add("$name.class")
        }
    }

    private fun writeIcons(jar: ZipFile, target: File, selected: Set<String>) {
        ZipOutputStream(target.outputStream().buffered()).use { output ->
            for (entry in jar.entries()) {
                // Retain the manifest, notices and resources, omitting the full Kotlin module index.
                if (entry.isDirectory || entry.name.endsWith(".kotlin_module")) continue
                if (entry.name.endsWith(".class") && entry.name !in selected) continue
                output.putNextEntry(ZipEntry(entry.name).apply { time = 0L })
                jar.getInputStream(entry).use { it.copyTo(output) }
                output.closeEntry()
            }
        }
    }

    @TaskAction
    fun packageIcons() {
        val coreJar = installedJars.single { it.name.startsWith("material-icons-core-desktop-") }
        val extendedJar = installedJars.single { it.name.startsWith("material-icons-extended-desktop-") }
        val pending = ArrayDeque<String>()
        for (file in installedJars) {
            if (file == coreJar || file == extendedJar) continue
            ZipFile(file).use { jar ->
                for (entry in jar.entries()) {
                    if (entry.name.endsWith(".class")) collectIcons(jar, entry, pending)
                }
            }
        }

        // Extended icons can refer to helpers in core. Follow references across both JARs.
        ZipFile(coreJar).use { core ->
            ZipFile(extendedJar).use { extended ->
                val selected = mutableSetOf<String>()
                while (pending.isNotEmpty()) {
                    val name = pending.removeFirst()
                    if (!selected.add(name)) continue
                    val jar = if (core.getEntry(name) != null) core else extended
                    val entry = checkNotNull(jar.getEntry(name)) { "Missing Material icon class: $name" }
                    collectIcons(jar, entry, pending)
                }
                check(selected.isNotEmpty()) { "No Material icon references found in installed libraries" }
                writeIcons(core, coreOutputJar.get().asFile, selected)
                writeIcons(extended, extendedOutputJar.get().asFile, selected)
                logger.lifecycle("Packaged ${selected.size} Material icon classes")
            }
        }
    }
}

val installedLibs = tasks.installDist.map { it.destinationDir.resolve("lib") }
val packageDesktopIcons = tasks.register<PackageDesktopIcons>("packageDesktopIcons") {
    dependsOn(tasks.installDist)
    installedJars.from(fileTree(installedLibs) { include("*.jar") })
    coreOutputJar.set(layout.buildDirectory.file("desktop-icons/material-icons-core-desktop.jar"))
    extendedOutputJar.set(layout.buildDirectory.file("desktop-icons/material-icons-extended-desktop.jar"))
}

apply(from = hostSources.file("platform.gradle.kts"))

tasks.named("check") {
    dependsOn(":verifyClientBoundaries")
}
