import com.android.build.api.dsl.CommonExtension
import javax.xml.parsers.DocumentBuilderFactory
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    id("com.android.application") version "9.5.3" apply false
    id("com.android.library") version "9.5.3" apply false
    id("org.jetbrains.kotlin.jvm") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.4.21" apply false
}

tasks.register<Delete>("clean") {
    delete(layout.buildDirectory)
}

// A single Compose source set is compiled against the native UI ABI of each host.
// The HTTP client, models and portable data logic come from one JVM artifact.
val clientSources = mapOf("main" to file("shared/ui"), "test" to file("shared/test"))
configure(listOfNotNull(findProject(":app"), project(":desktop"))) {
    pluginManager.withPlugin("org.jetbrains.kotlin.plugin.compose") {
        val android = extensions.findByType<CommonExtension>()
        for ((name, source) in clientSources) {
            if (android != null) {
                android.sourceSets.getByName(name).kotlin.directories.add(source.absolutePath)
            } else {
                extensions.getByType<KotlinJvmProjectExtension>().sourceSets.getByName(name).kotlin.srcDir(source)
            }
        }
        dependencies {
            add("implementation", project(":client-core"))
        }
    }
}

val verifyClientBoundaries = tasks.register("verifyClientBoundaries") {
    group = "verification"
    description = "Checks platform dependencies at the client boundary."
    val common = fileTree("shared") { include("ui/**/*.kt", "*/src/main/**/*.kt") }
    val desktop = fileTree(project(":desktop").file("src/main")) { include("**/*.kt") }
    val desktopTests = fileTree(project(":desktop").file("src/test")) { include("**/*.kt") }
    val uiRoot = file("shared/ui")
    val hostKotlin = fileTree("platforms") {
        include("**/src/main/**/*.kt", "**/src/windowsMain/**/*.kt")
        exclude("**/build/**")
    }
    inputs.files(hostKotlin).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(common, desktop, desktopTests).withPathSensitivity(PathSensitivity.RELATIVE)
    val root = layout.projectDirectory.asFile

    doLast {
        val errors = mutableListOf<String>()
        val osApi = Regex("""(?m)^\s*import\s+(?:com\.sun\.jna\.|org\.eclipse\.swt\.)|System\.(?:getenv\("LOCALAPPDATA"|getProperty\("os\.name")""")
        val hostApi = Regex("""(?m)^\s*import\s+(?:android\.|androidx\.(?:activity|fragment|lifecycle|core)\.|androidx\.compose\.ui\.(?:awt\.|platform\.Local(?:View|Context)\b)|java\.awt\.|javax\.swing\.|javafx\.)""")
        fun errorAt(file: File, reason: String) {
            errors.add(file.relativeTo(root).invariantSeparatorsPath + " — " + reason)
        }
        fun checkImports(files: FileCollection, reason: String, forbidden: (String) -> Boolean) {
            for (file in files) {
                if (forbidden(file.readText())) errorAt(file, reason)
            }
        }
        checkImports(common, "Move platform dependencies to a host binding") {
            hostApi.containsMatchIn(it) || osApi.containsMatchIn(it)
        }
        // The bytecode audit identifies sources by package and the JVM SourceFile attribute.
        val packages = Regex("""(?m)^\s*package\s+([\w.]+)""")
        for (file in hostKotlin) {
            val name = packages.find(file.readText())?.groupValues?.get(1) ?: continue
            val shared = uiRoot.resolve(name.replace('.', '/')).resolve(file.name)
            if (shared.isFile) errorAt(file, "Ambiguous shared UI filename: " + shared.relativeTo(uiRoot))
        }
        val nativeImports = Regex("""(?m)^\s*import\s+com\.sun\.jna\.""")
        checkImports(desktopTests, "Move native tests to the OS-specific test source set", nativeImports::containsMatchIn)
        checkImports(desktop, "OS-specific dependency in the portable desktop host", osApi::containsMatchIn)
        check(errors.isEmpty()) { errors.joinToString("\n") }
    }
}

tasks.register("checkClient") {
    group = "verification"
    description = "Verifies client boundaries, runs unit tests and compiles Android device tests."
    dependsOn(verifyClientBoundaries, ":client-data:test", ":client-player:test", ":client-core:test", ":desktop:test")
    val app = findProject(":app") ?: return@register
    dependsOn(":app:testDebugUnitTest", ":data:testDebugUnitTest", ":client-check:test")
    // Keep device tests compatible with the shared API even on hosts without an emulator.
    for (module in listOf(":app", ":data")) {
        dependsOn("$module:compileDebugAndroidTestKotlin", "$module:compileDebugAndroidTestJavaWithJavac")
    }

    // Both hosts compile shared/test. Check what actually ran, including filtered or ignored tests.
    val sharedTests = file("shared/test")
    val androidResults = app.layout.buildDirectory.dir("test-results/testDebugUnitTest")
    val desktopResults = project(":desktop").layout.buildDirectory.dir("test-results/test")
    doLast {
        val xml = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }.newDocumentBuilder()
        fun tests(directory: File, suite: String): List<String> {
            val report = directory.resolve("TEST-$suite.xml")
            check(report.isFile) { "Missing shared test report: $report" }
            val root = xml.parse(report).documentElement
            val cases = root.getElementsByTagName("testcase")
            check(cases.length > 0 && root.getElementsByTagName("skipped").length == 0) {
                "Empty or skipped shared tests in $report"
            }
            return List(cases.length) { cases.item(it).attributes.getNamedItem("name").nodeValue }.sorted()
        }
        val suites = sharedTests.walkTopDown().filter { it.isFile && it.name.endsWith("Test.kt") }.toList()
        check(suites.isNotEmpty()) { "No shared client tests found in $sharedTests" }
        val count = suites.sumOf { source ->
            val suite = source.relativeTo(sharedTests).invariantSeparatorsPath.removeSuffix(".kt").replace('/', '.')
            val android = tests(androidResults.get().asFile, suite)
            val desktop = tests(desktopResults.get().asFile, suite)
            check(android == desktop) {
                "$suite differs between clients. Android only: ${android - desktop}. Desktop only: ${desktop - android}."
            }
            android.size
        }
        logger.lifecycle("Matched $count shared tests in ${suites.size} suites on Android and desktop.")
    }
}
