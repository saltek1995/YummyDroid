plugins { java }

java { toolchain.languageVersion.set(JavaLanguageVersion.of(21)) }

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.ow2.asm:asm:9.9.1")
}

tasks.test {
    val ui = rootProject.file("shared/ui")
    inputs.dir(ui).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("ui", ui.absolutePath)

    // Read the same runtime bytecode shipped to each host in one archive per module.
    fun binary(module: String, task: String, path: String) {
        dependsOn(":$module:$task")
        val archive = project(":$module").layout.buildDirectory.file(path).get().asFile
        inputs.file(archive).withPropertyName(module).withPathSensitivity(PathSensitivity.NONE)
        systemProperty(module, archive.absolutePath)
    }

    binary("app", "bundleDebugClassesToRuntimeJar",
        "intermediates/runtime_app_classes_jar/debug/bundleDebugClassesToRuntimeJar/classes.jar")
    binary("data", "bundleLibRuntimeToJarDebug",
        "intermediates/runtime_library_classes_jar/debug/bundleLibRuntimeToJarDebug/classes.jar")
    for (module in listOf("desktop", "client-core", "client-data", "client-player")) {
        binary(module, "jar", "libs/$module.jar")
    }
    testLogging.showStandardStreams = true
}
