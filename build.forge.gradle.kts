import groovy.json.JsonOutput
import net.neoforged.moddevgradle.legacyforge.dsl.MixinExtension

plugins {
    java
    id("net.neoforged.moddev.legacyforge") version "2.0.141"
}

apply(from = rootProject.file("build.common.gradle.kts"))
val railways = path.startsWith(":railways-compat:")
val clientSmoke = providers.gradleProperty("clientSmoke").isPresent
val lodClient = providers.gradleProperty("lodClient").isPresent
val create = "com.simibubi.create:create-1.20.1:6.0.8-289:slim"
val flywheel = "dev.engine-room.flywheel:flywheel-forge-1.20.1:1.0.5"
val ponder = "net.createmod.ponder:Ponder-Forge-1.20.1:1.0.91"
val registrate = "com.tterrag.registrate:Registrate:MC1.20-1.3.3"
val embeddium = "maven.modrinth:embeddium:0.3.31+mc1.20.1"
val smoke = if (railways) null else sourceSets.create("smoke") {
    compileClasspath += sourceSets.main.get().output + sourceSets.main.get().compileClasspath
}

if (smoke != null) afterEvaluate {
    smoke.java.setSrcDirs(listOf(rootProject.file("src/smoke/java")))
    smoke.resources.setSrcDirs(listOf(rootProject.file("src/smoke/resources")))
}

legacyForge {
    version = (property("loaderVersion") as String)
    mods {
        register(if (railways) "noxy_railways_compat" else "voxy_distant") { sourceSet(sourceSets.main.get()) }
        if (clientSmoke && smoke != null) register("distant_smoke") { sourceSet(smoke) }
    }
    if (!railways) runs {
        configureEach { gameDirectory = rootProject.file(".run") }
        register("client") { client() }
        register("server") { server(); programArgument("--nogui") }
        if (clientSmoke) register("data") {
            data()
            systemProperty("voxyDistant.clientSmoke", "true")
            programArguments.addAll("--mod", "distant_smoke", "--all", "--output", "generated-smoke")
        }
    }
}

dependencies {
    listOf(create, "dev.engine-room.flywheel:flywheel-forge-api-1.20.1:1.0.5", flywheel, ponder, registrate).forEach { add("modCompileOnly", it) }
    if (railways) {
        add("modCompileOnly", "dev.local.ncraft:steamrails:1.7.3-local")
    } else {
        add("modCompileOnly", embeddium)
        add("modCompileOnly", "maven.modrinth:oculus:1.20.1-1.8.0")
        if (providers.gradleProperty("lodCreate").isPresent) {
            listOf(create, flywheel, ponder, registrate, "dev.mrjulsen:createthreadedtrains:1.0.0-local").forEach { add("modRuntimeOnly", it) }
        }
        if (clientSmoke || lodClient) {
            runtimeOnly(files(project.extra["voxyJar"]))
            add("modRuntimeOnly", embeddium)
        }
        if (providers.gradleProperty("lodBenchmark").isPresent) add("modRuntimeOnly", "maven.modrinth:chunky:4FTDk9wv")
        compileOnly("org.spongepowered:mixin:0.8.7")
        annotationProcessor("org.spongepowered:mixin:0.8.7:processor")
        compileOnly("io.github.llamalad7:mixinextras-common:0.5.4")
        implementation("io.github.llamalad7:mixinextras-forge:0.5.4")
        add("jarJar", "io.github.llamalad7:mixinextras-forge:0.5.4")
        if (!clientSmoke && !lodClient) add("additionalRuntimeClasspath", "org.rocksdb:rocksdbjni:10.2.1")
        if (!clientSmoke || lodClient) add("additionalRuntimeClasspath", "com.github.luben:zstd-jni:1.5.7-6")
    }
}

if (!railways) {
    extensions.configure<MixinExtension> {
        add(sourceSets.main.get(), "voxy_distant.refmap.json")
        config("voxy_distant.mixins.json")
    }
    tasks.named<Jar>("jar") { manifest.attributes("MixinConfigs" to "voxy_distant.mixins.json") }
    for ((name, runName) in mapOf("writeClientLaunch" to "Client", "writeSmokeLaunch" to "Server")) {
        tasks.register(name) {
            dependsOn("prepare${runName}Run")
            if (runName == "Server") dependsOn("smokeClasses")
            doLast {
                val run = tasks.named<JavaExec>("run$runName").get()
                val java = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }.get().executablePath.asFile.absolutePath
                val folders = listOf("classes/java/main", "resources/main").joinToString(";") { "voxy_distant%%${layout.buildDirectory.dir(it).get().asFile}" }
                val classpath = sourceSets.main.get().output.files + configurations.runtimeClasspath.get().files +
                    configurations.getByName("additionalRuntimeClasspath").files + configurations.filter { it.name.contains("devLaunch", true) }.flatMap { it.files }
                val args = listOf(java) + run.allJvmArgs + listOf("-cp", classpath.joinToString(File.pathSeparator), run.mainClass.get()) + run.args.orEmpty()
                val file = if (runName == "Server") "smoke-launch.json" else "client-launch.json"
                layout.buildDirectory.file(file).get().asFile.writeText(JsonOutput.toJson(mapOf("args" to args, "mod_classes" to folders)))
            }
        }
    }
}
