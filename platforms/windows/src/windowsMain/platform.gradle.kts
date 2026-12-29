import java.util.zip.ZipFile
import java.security.MessageDigest

val jnaVersion = "5.19.1"
val heif = configurations.create("windowsHeif") { isTransitive = false }
dependencies {
    add(heif.name, "nuget:libheif.native.runtime:1.20.2@nupkg")
    add("implementation", "org.jetbrains.compose.desktop:desktop-jvm-windows-x64:1.13.0")
    add("implementation", "net.java.dev.jna:jna-platform:$jnaVersion")
}

// Skiko's Windows build has no AVIF decoder. Ship the same native codec for development and jpackage.
val unpackHeif = tasks.register<Sync>("unpackWindowsHeif") {
    val archive = heif.elements.map { it.single().asFile }
    inputs.file(archive)
    from(zipTree(archive)) {
        include("runtimes/win-x64/native/libheif.dll", "README.md")
        eachFile { path = if (name == "README.md") "libheif-NOTICE.md" else name }
        includeEmptyDirs = false
    }
    into(layout.buildDirectory.dir("windows-heif"))
    doFirst {
        val digest = MessageDigest.getInstance("SHA-256").digest(archive.get().readBytes())
        check(java.util.HexFormat.of().formatHex(digest) == "fcd59e16e4a59871d811fe73b7bc0503f17ebe8f3de28ddd2f626172cdacd989") {
            "Unexpected Windows libheif archive"
        }
    }
}
val heifPath = layout.buildDirectory.file("windows-heif/libheif.dll").get().asFile.absolutePath
tasks.withType<Test>().configureEach {
    dependsOn(unpackHeif)
    systemProperty("yummydroid.heif.path", heifPath)
}
tasks.named<JavaExec>("run") {
    dependsOn(unpackHeif)
    systemProperty("yummydroid.heif.path", heifPath)
}

// Windows loads the JVM's CRT before the codec. Keep the toolchain installation untouched.
class WindowsJavaLauncher(jdk: JavaLauncher, private val javaExe: RegularFile) : JavaLauncher by jdk {
    override fun getExecutablePath() = javaExe
}

if (System.getProperty("os.name").startsWith("Windows")) {
    val jdk = extensions.getByType<JavaToolchainService>()
        .launcherFor(extensions.getByType<JavaPluginExtension>().toolchain)
    val runtime = layout.buildDirectory.dir("windows-java").get()
    val prepareJava = tasks.register<Sync>("prepareWindowsJava") {
        val home = jdk.get().metadata.installationPath
        val crt = providers.exec {
            commandLine("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File",
                layout.projectDirectory.file("windows-crt.ps1"), "-RuntimeBin", home.dir("bin"))
        }.standardOutput.asText.map { it.lineSequence().filter(String::isNotBlank).toList() }
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        from(crt) { into("bin") }
        from(home) {
            include("bin/**", "lib/**", "conf/**", "legal/**", "release")
            exclude("lib/src.zip")
        }
        into(runtime)
    }
    val launcher = jdk.map { WindowsJavaLauncher(it, runtime.file("bin/java.exe")) }
    tasks.withType<Test>().configureEach {
        dependsOn(prepareJava)
        javaLauncher.set(launcher)
    }
    tasks.named<JavaExec>("run") {
        dependsOn(prepareJava)
        javaLauncher.set(launcher)
    }
}

// Compose's Windows dependency still brings in Skiko natives for every OS and CPU.
configurations.named("runtimeClasspath") {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.jetbrains.skiko" && requested.name == "skiko-awt-runtime-all") {
            useTarget("org.jetbrains.skiko:skiko-awt-runtime-windows-x64:${requested.version}")
        }
    }
}

val install = tasks.named<Sync>("installDist")
val installedLibs = install.map { it.destinationDir.resolve("lib") }
val packageDesktopIcons = tasks.named("packageDesktopIcons")
val jnaJarName = "jna-$jnaVersion.jar"
val packageWindowsJna = tasks.register<Zip>("packageWindowsJna") {
    dependsOn(install)
    val sourceName = jnaJarName
    val nativePath = "com/sun/jna/win32-x86-64/jnidispatch.dll"
    from(zipTree(installedLibs.map { it.resolve(sourceName) })) {
        exclude { it.name.contains("jnidispatch.") && it.path != nativePath }
    }
    includeEmptyDirs = false
    archiveFileName.set(sourceName)
    destinationDirectory.set(layout.buildDirectory.dir("windows-jna"))
    doLast {
        ZipFile(archiveFile.get().asFile).use { jar ->
            check((jar.getEntry(nativePath)?.size ?: 0L) > 0) { "Missing $nativePath in ${jar.name}" }
        }
    }
}

val prepareWindowsLibs = tasks.register<Sync>("prepareWindowsLibs") {
    dependsOn(":verifyClientBoundaries")
    group = "distribution"
    description = "Stage the Windows x64 runtime libraries for jpackage."
    from(installedLibs) {
        exclude("material-icons-core-desktop-*.jar", "material-icons-extended-desktop-*.jar", jnaJarName)
    }
    from(packageDesktopIcons)
    from(packageWindowsJna)
    from(unpackHeif)
    into(layout.buildDirectory.dir("windows-libs"))
    doLast {
        val runtime = destinationDir.listFiles()!!.single { it.name.startsWith("skiko-awt-runtime-") }
        check(runtime.name.startsWith("skiko-awt-runtime-windows-x64-")) { "Unexpected Skiko runtime: $runtime" }
        ZipFile(runtime).use { jar ->
            for (name in listOf("skiko-windows-x64.dll", "skiko-windows-x64.dll.sha256", "icudtl.dat")) {
                check((jar.getEntry(name)?.size ?: 0L) > 0) { "Missing $name in $runtime" }
            }
        }
    }
}

// Only running or packaging the Windows app requires the native WebView2 host.
if (System.getProperty("os.name").startsWith("Windows")) {
    val webView = configurations.create("windowsWebView") { isTransitive = false }
    dependencies.add(webView.name, "nuget:microsoft.web.webview2:1.0.4443.33@nupkg")
    val sdk = layout.buildDirectory.dir("windows-webview-sdk").get()
    val unpackWebView = tasks.register<Sync>("unpackWindowsWebView") {
        val packages = webView
        inputs.files(packages)
        from(provider { zipTree(packages.singleFile) }) {
            include("build/native/include/*.h", "build/native/x64/WebView2LoaderStatic.lib", "LICENSE.txt", "NOTICE.txt")
            includeEmptyDirs = false
        }
        into(sdk)
        doFirst {
            val digest = MessageDigest.getInstance("SHA-256").digest(packages.singleFile.readBytes())
            check(java.util.HexFormat.of().formatHex(digest) == "a570cb0767db31c525040c4f889aa32cedbd71ff92d5fc2e0e98b85f9530d44b") {
                "Unexpected Microsoft.Web.WebView2 archive"
            }
        }
    }
    val output = layout.buildDirectory.dir("windows-webview").get()
    val dll = output.file("YummyWebView.dll")
    val buildWebPlayer = tasks.register<Exec>("buildWindowsWebPlayer") {
        val script = layout.projectDirectory.file("build-web-player.ps1")
        val source = layout.projectDirectory.file("src/windowsMain/native/WebPlayer.cpp")
        inputs.files(unpackWebView, script, source)
        outputs.file(dll)
        commandLine("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", script,
            "-SdkDir", sdk, "-Source", source, "-OutputDir", output)
    }
    tasks.named<JavaExec>("run") {
        dependsOn(buildWebPlayer)
        systemProperty("yummydroid.webview.path", dll.asFile.absolutePath)
    }
    prepareWindowsLibs.configure {
        from(buildWebPlayer)
        from(unpackWebView) {
            include("LICENSE.txt", "NOTICE.txt")
            rename { "WebView2-$it" }
        }
    }
}
