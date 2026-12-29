plugins { java }

java { toolchain.languageVersion.set(JavaLanguageVersion.of(21)) }

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.ow2.asm:asm:9.9.1")
}

tasks.test {
    fun source(name: String, directory: File) {
        inputs.dir(directory).withPathSensitivity(PathSensitivity.RELATIVE)
        systemProperty(name, directory.absolutePath)
    }

    source("ui", rootProject.file("shared/ui"))
    for (module in listOf("app", "data")) {
        dependsOn(":${module}:compileDebugKotlin")
        source(module, project(":$module").layout.buildDirectory
            .dir("intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes").get().asFile)
    }
    for (module in listOf("desktop", "client-core", "client-data", "client-player")) {
        dependsOn(":${module}:compileKotlin")
        source(module, project(":$module").layout.buildDirectory.dir("classes/kotlin/main").get().asFile)
    }
    testLogging.showStandardStreams = true
}
