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
        applicationId = if (uiPreview) "me.yummydroid.app.preview" else "me.yummydroid.app"
        buildConfigField("boolean", "UI_PREVIEW", uiPreview.toString())
        manifestPlaceholders["appLabel"] = if (uiPreview) "YummyDroid Preview" else "@string/app_name"
        manifestPlaceholders["verifyLinks"] = (!uiPreview).toString()
        minSdk = 26
        targetSdk = 37
        versionCode = 531
        versionName = "1.5.16"
        buildConfigField("String", "CAST_RECEIVER_APP_ID", "\"$castReceiverAppId\"")
    }

    buildFeatures {
        compose = true
        buildConfig = true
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
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    testOptions.unitTests.isIncludeAndroidResources = true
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

dependencies {
    implementation(project(":data"))

    implementation(platform("androidx.compose:compose-bom:2026.12.00"))

    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-extended")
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
