plugins {
    id("com.gtnewhorizons.gtnhconvention")
}

extra["modVersion"] = "0.1.0-alpha.1"
version = extra["modVersion"]!!
java.toolchain.languageVersion.set(JavaLanguageVersion.of(21))

val gameDirectory = providers.gradleProperty("gtnhGameDir").orNull
val prismLibraries = providers.gradleProperty("prismLibraries").orNull
val lwjglVersion = "3.4.3"

val rendererCore = evaluationDependsOn(":renderer-core")
val rendererCoreSources = rendererCore.extensions.getByType<SourceSetContainer>().named("main")

dependencies {
    implementation(project(":renderer-core"))
    if (gameDirectory != null) {
        compileOnly(files(fileTree("$gameDirectory/mods") {
            include("angelica-2.2.43.jar", "lwjgl3ify-3.0.42.jar", "gtnhlib-0.11.54.jar")
            include("angelica-2.2.46.jar", "lwjgl3ify-3.1.0.jar", "gtnhlib-0.11.58.jar")
            include("+unimixins-all-1.7.10-0.3.1.jar")
        }))
    } else {
        compileOnly("com.github.GTNewHorizons:Angelica:2.2.43:dev") { isTransitive = false }
        compileOnly("com.github.GTNewHorizons:GTNHLib:0.11.54:dev") { isTransitive = false }
        compileOnly("com.github.GTNewHorizons:lwjgl3ify:3.0.42:dev") { isTransitive = false }
    }
    for (module in listOf("lwjgl", "lwjgl-opengl", "lwjgl-sdl")) {
        if (prismLibraries != null) {
            compileOnly(files("$prismLibraries/org/lwjgl/$module/$lwjglVersion/$module-$lwjglVersion.jar"))
        } else {
            compileOnly("org.lwjgl:$module:$lwjglVersion") { isTransitive = false }
        }
    }
    compileOnly("org.joml:joml:1.10.8")
    compileOnly("it.unimi.dsi:fastutil:8.5.18")
    testImplementation("org.joml:joml:1.10.8")
    testImplementation(platform("org.junit:junit-bom:5.9.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    if (name == "compileJava" || name == "compileTestJava") options.release.set(17)
    if (name == "compileMcLauncherJava" || name == "compilePatchedMcJava") {
        javaCompiler.set(javaToolchains.compilerFor {
            languageVersion.set(JavaLanguageVersion.of(8))
            vendor.set(JvmVendorSpec.AZUL)
        })
    }
}

tasks.test {
    useJUnitPlatform()
}

tasks.jar {
    from("LICENSE", "NOTICE", "THIRD_PARTY_NOTICES.md")
    from(rendererCoreSources.map { it.output })
}

tasks.named<Jar>("sourcesJar") {
    from(rendererCoreSources.map { it.allSource })
}
