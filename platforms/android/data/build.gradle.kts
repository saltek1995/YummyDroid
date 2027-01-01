plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "me.yummydroid.app.data"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        minSdk = 24
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    sourceSets.getByName("test").kotlin.directories.add(rootProject.file("platforms/android/shared/src/test/kotlin").absolutePath)

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

kotlin {
    jvmToolchain(21)
}

// Include the offline compatibility diagnostic only when an archive is supplied.
val allohaArchive = providers.environmentVariable("YUMMY_ALLOHA_BOOTSTRAP_ARCHIVE")
    .filter { it.isNotBlank() }.map { rootProject.file(it) }
tasks.withType<Test>().configureEach {
    val archive = allohaArchive.orNull
    if (archive == null) {
        exclude("**/AllohaArchiveCompatibilityTest.class")
    } else {
        inputs.files(archive.resolve("alloha.html"), archive.resolve("alloha-app.js"))
        systemProperty("alloha.archive", archive.absolutePath)
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    api(project(":client-data"))

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.webkit:webkit:1.18.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    testImplementation(kotlin("test-junit"))
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:5.5.1")
    testImplementation("com.squareup.okhttp3:okhttp-tls:5.5.1")
}
