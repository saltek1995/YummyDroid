import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.objectweb.asm.ClassReader

val castReceiverAppId = providers.gradleProperty("yummydroid.castReceiverAppId")
    .orElse(providers.environmentVariable("YUMMYDROID_CAST_RECEIVER_APP_ID"))
    .orNull
    .orEmpty()
    .replace("\\", "\\\\")
    .replace("\"", "\\\"")

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val uiPreview = providers.gradleProperty("uiPreview").map(String::toBoolean).getOrElse(false)

android {
    namespace = "me.yummydroid.app"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        val appId = if (uiPreview) "me.yummydroid.app.preview" else "me.yummydroid.app"
        applicationId = appId
        resValue("string", "search_suggest_authority", "$appId.search")
        resValue("string", "search_shortcut_package", appId)
        buildConfigField("boolean", "UI_PREVIEW", uiPreview.toString())
        manifestPlaceholders["appLabel"] = if (uiPreview) "YummyDroid Preview" else "@string/app_name"
        manifestPlaceholders["verifyLinks"] = (!uiPreview).toString()
        minSdk = 24
        targetSdk = 37
        versionCode = 535
        versionName = providers.gradleProperty("clientVersion").get()
        buildConfigField("String", "CAST_RECEIVER_APP_ID", "\"$castReceiverAppId\"")
    }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }

    bundle {
        language {
            enableSplit = false
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    testOptions.unitTests.isIncludeAndroidResources = true
    for (tests in listOf("test", "androidTest")) {
        sourceSets.getByName(tests).kotlin.directories.add("src/sharedTest/kotlin")
    }
    sourceSets.getByName("main").res.directories.add(rootProject.file("shared/resources").absolutePath)
    sourceSets.getByName("androidTest").assets.directories.add("src/test/resources")
}

androidComponents.onVariants { variant ->
    val buildType = variant.buildType
    variant.outputs.forEach { output ->
        output.outputFileName.set(output.versionName.orElse("dev").map { version ->
            when {
                uiPreview -> "YummyDroidPreview-$version.apk"
                buildType == "release" -> "YummyDroid-$version.apk"
                else -> "YummyDroid-$version-$buildType.apk"
            }
        })
    }
}

// Wall-clock playback scenarios take minutes and are an explicit diagnostic run.
val runRealtimePlaybackTests = providers.gradleProperty("runRealtimePlaybackTests")
    .map(String::toBoolean).orElse(false)
tasks.withType<Test>().configureEach {
    if (!runRealtimePlaybackTests.get()) {
        exclude("**/RealTimeBufferingIntegrationTest.class")
    }
}

kotlin {
    jvmToolchain(21)
}

// R8 already removes unused icons in release. Keep the full Kotlin API on the
// debug compile classpath, but avoid dexing thousands of unused vector getters.
@CacheableTask
abstract class PackageDebugIcons : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val iconAars: ConfigurableFileCollection

    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:OutputFile
    abstract val outputJar: RegularFileProperty

    private fun classes(module: String): ZipFile {
        val jar = temporaryDir.resolve("$module.jar")
        ZipFile(iconAars.single { it.name.startsWith("material-icons-$module-") }).use { aar ->
            aar.getInputStream(aar.getEntry("classes.jar")).use { input ->
                jar.outputStream().use { input.copyTo(it) }
            }
        }
        return ZipFile(jar)
    }

    private fun select(core: ZipFile, extended: ZipFile): Set<String>? {
        val iconImport = Regex("""\s*import\s+(androidx\.compose\.material\.icons\.[\w.]+)(?:\s+as\s+\w+)?\s*;?\s*(?://.*)?""")
        val pending = ArrayDeque<String>()
        for (source in sources) {
            source.useLines { lines ->
                for (line in lines) {
                    if ("androidx.compose.material.icons" !in line) continue
                    // Wildcards and unsupported references require the full library.
                    val name = iconImport.matchEntire(line)?.groupValues?.get(1) ?: return null
                    if (name != "androidx.compose.material.icons.Icons") {
                        pending.add(name.replace('.', '/') + "Kt.class")
                    }
                }
            }
        }

        val selected = mutableSetOf<String>()
        while (pending.isNotEmpty()) {
            val name = pending.removeFirst()
            if (core.getEntry(name) != null || !selected.add(name)) continue
            val entry = extended.getEntry(name) ?: return null
            // Follow getter references, including delegates to AutoMirrored icons.
            val reader = extended.getInputStream(entry).use { ClassReader(it) }
            val buffer = CharArray(reader.maxStringLength)
            for (index in 1 until reader.itemCount) {
                val offset = reader.getItem(index)
                if (offset == 0 || reader.readByte(offset - 1) != 7) continue
                val owner = reader.readUTF8(offset, buffer)
                if (owner.startsWith("androidx/compose/material/icons/")) pending.add("$owner.class")
            }
        }
        return selected
    }

    @TaskAction
    fun packageIcons() {
        val output = outputJar.get().asFile
        classes("extended").use { extended ->
            val selected = classes("core").use { select(it, extended) }
            if (selected == null) {
                logger.warn("Unsupported Material icon reference. Packaging the full extended icon library.")
                File(extended.name).copyTo(output, overwrite = true)
                return
            }
            ZipOutputStream(output.outputStream().buffered()).use { jar ->
                for (entry in extended.entries()) {
                    if (entry.isDirectory || entry.name.endsWith(".kotlin_module")) continue
                    if (entry.name.endsWith(".class") && entry.name !in selected) continue
                    jar.putNextEntry(ZipEntry(entry.name).apply { time = 0L })
                    extended.getInputStream(entry).use { it.copyTo(jar) }
                    jar.closeEntry()
                }
            }
            logger.lifecycle("Packaged ${selected.size} extended Material icon classes for debug")
        }
    }
}

androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) { variant ->
    val icons = variant.compileConfiguration.incoming.artifactView {
        componentFilter {
            it is ModuleComponentIdentifier && it.group == "androidx.compose.material" &&
                it.module.startsWith("material-icons-")
        }
    }.files
    val sourceDirs = variant.components.flatMap {
        listOfNotNull(it.sources.kotlin?.static, it.sources.java?.static)
    }
    val sourceFiles = files(sourceDirs).asFileTree.matching { include("**/*.kt", "**/*.java") }
    val compactIcons = tasks.register<PackageDebugIcons>("packageDebugIcons") {
        iconAars.from(icons)
        sources.from(sourceFiles)
        outputJar.set(layout.buildDirectory.file("debug-icons/material-icons-extended.jar"))
    }
    dependencies.add("debugRuntimeOnly", files(compactIcons))
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    implementation(project(":data"))
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")

    implementation(platform("androidx.compose:compose-bom:2026.12.00"))

    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.compose.foundation:foundation")
    releaseImplementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.material:material-icons-core")
    debugCompileOnly("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-process:2.11.1")
    implementation("androidx.media:media:1.8.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.11.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.11.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.11.1")
    implementation("androidx.media3:media3-cast:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    implementation("androidx.webkit:webkit:1.18.0")
    implementation("androidx.fragment:fragment-ktx:1.9.1")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("com.github.hCaptcha.hcaptcha-android-sdk:sdk:5.0.1")
    implementation("com.google.android.gms:play-services-cast:23.0.0")
    implementation("com.google.android.gms:play-services-cast-framework:23.0.0")

    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("me.saket.telephoto:zoomable:0.19.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.11.0")
    implementation("androidx.credentials:credentials:1.6.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.6.0")
    implementation("com.google.android.gms:play-services-auth-blockstore:16.4.0")

    testImplementation(kotlin("test-junit"))
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.media3:media3-test-utils:1.11.1")
    testImplementation("androidx.media3:media3-test-utils-robolectric:1.11.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:5.5.1")
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:5.5.1")
    androidTestImplementation("com.squareup.okhttp3:okhttp-tls:5.5.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

tasks.named("check") {
    dependsOn(":verifyClientBoundaries")
}
