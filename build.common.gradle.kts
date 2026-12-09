import dev.kikugie.stonecutter.build.StonecutterBuildExtension
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

val loader = (property("loader") as String)
val minecraft = (property("minecraft") as String)
val railways = path.startsWith(":railways-compat:")
val tree = if (railways) project(":railways-compat") else rootProject
val platform = providers.gradleProperty("nativePlatform").orElse("windows").get()
val modVersion = (property("modVersion") as String)
val modId = if (railways) "noxy_railways_compat" else "voxy_distant"
val nativeFiles = when (platform) {
    "windows" -> mapOf("rocksdbjni" to setOf("librocksdbjni-win64.dll"), "zstd-jni" to setOf("win/amd64/libzstd-jni-1.5.7-6.dll"))
    "linux" -> mapOf("rocksdbjni" to setOf("librocksdbjni-linux64.so", "librocksdbjni-linux64-musl.so"), "zstd-jni" to setOf("linux/amd64/libzstd-jni-1.5.7-6.so"))
    "macos-arm64" -> mapOf("rocksdbjni" to setOf("librocksdbjni-osx-arm64.jnilib"), "zstd-jni" to setOf("darwin/aarch64/libzstd-jni-1.5.7-6.dylib"))
    else -> throw GradleException("Unknown nativePlatform '$platform'; use windows, linux or macos-arm64")
}

group = "dev.voxydistant"
version = "$modVersion-$loader-$minecraft"
extensions.configure<BasePluginExtension> { archivesName.set(if (railways) "noxy-railways-compat" else "voxy-distant") }
extensions.configure<JavaPluginExtension> { toolchain.languageVersion.set(JavaLanguageVersion.of(21)) }
apply(plugin = "dev.kikugie.stonecutter")

extensions.configure<StonecutterBuildExtension> {
    if (loader == "forge") {
        replacements.string(object : Action<dev.kikugie.stonecutter.build.config.ReplacementContainer.StringReplacementSpec> {
            override fun execute(spec: dev.kikugie.stonecutter.build.config.ReplacementContainer.StringReplacementSpec) {
                spec.direction.set(true)
                spec.replace("net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(", "new net.minecraft.resources.ResourceLocation(")
                spec.replace(".connection.getConnection()", ".connection.connection")
                spec.replace(".getAverageTickTimeNanos() / 1_000_000.0", ".getAverageTickTime()")
                spec.replace(".getTimer().getGameTimeDeltaPartialTick(false)", ".getFrameTime()")
                spec.replace(".isSectionCompiled(", ".isChunkCompiled(")
                spec.replace("NbtAccounter.create(budget)", "new NbtAccounter(budget)")
                spec.replace(".skip(input, accounter)", ".skip(input)")
                spec.replace(".load(input, accounter)", ".load(input, 1, accounter)")
                spec.replace(".saveWithoutMetadata(block.getLevel().registryAccess())", ".saveWithoutMetadata()")
                spec.replace(".saveWithoutMetadata(track.getLevel().registryAccess())", ".saveWithoutMetadata()")
                spec.replace("addVertex(float x, float y, float z)", "vertex(double x, double y, double z)")
                spec.replace("VertexConsumer setNormal(", "VertexConsumer normal(")
                spec.replace("VertexConsumer setUv(", "VertexConsumer uv(")
                spec.replace("VertexConsumer setColor(", "VertexConsumer color(")
                spec.replace("VertexConsumer setUv1(", "VertexConsumer overlayCoords(")
                spec.replace("VertexConsumer setUv2(", "VertexConsumer uv2(")
                spec.replace("net.caffeinemc.mods.sodium", "me.jellysquid.mods.sodium")
                spec.replace("ResourceLocation.fromNamespaceAndPath(", "new ResourceLocation(")
                spec.replace("ResourceLocation.parse(", "new ResourceLocation(")
                spec.replace("ModConfigSpec.", "ForgeConfigSpec.")
                spec.replace("ModConfigSpec SPEC", "ForgeConfigSpec SPEC")
                spec.replace("net.minecraft.world.level.chunk.status.ChunkStatus", "net.minecraft.world.level.chunk.ChunkStatus")
            }
        })
    }
}

repositories {
    maven(rootProject.file("../.upstream/maven")) {
        content {
            listOf("com.simibubi.create", "dev.engine-room.flywheel", "net.createmod.ponder", "com.tterrag.registrate", "dev.mrjulsen", "dev.local.ncraft").forEach { includeGroup(it) }
        }
    }
    mavenCentral()
    maven("https://api.modrinth.com/maven") { content { includeGroup("maven.modrinth") } }
    maven("https://maven.createmod.net") {
        content { listOf("com.simibubi.create", "dev.engine-room.flywheel", "net.createmod.ponder").forEach { includeGroup(it) } }
    }
    maven("https://maven.tterrag.com") { content { includeGroup("com.tterrag.registrate") } }
}

val diagnosticSource = if (railways) null else tasks.register<Copy>("generateDiagnosticLog") {
    from(rootProject.file("../noxy/src/main/java/me/cortex/voxy/common/DiagnosticLog.java"))
    into(layout.buildDirectory.dir("generated/diagnostics/dev/voxydistant"))
    filter { line -> line.replace("package me.cortex.voxy.common;", "package dev.voxydistant;") }
}

afterEvaluate {
    extensions.configure<SourceSetContainer> {
        named("main") {
            java.setSrcDirs(listOf(layout.buildDirectory.dir("generated/stonecutter/main/java"), tree.file("src/$loader/java")))
            diagnosticSource?.let { java.srcDir(layout.buildDirectory.dir("generated/diagnostics")) }
            resources.setSrcDirs(listOf(layout.buildDirectory.dir("generated/stonecutter/main/resources"), file("src/main/resources")))
        }
        if (!railways) named("test") {
            java.setSrcDirs(listOf(layout.buildDirectory.dir("generated/stonecutter/test/java")))
            compileClasspath += getByName("main").compileClasspath
            runtimeClasspath += getByName("main").runtimeClasspath
            // Exercise Create carriages and the Voxy render gate with the mapped dependencies used to compile.
            runtimeClasspath += getByName("main").compileClasspath.filter {
                it.name.lowercase().contains(Regex("create-1\\.2[01]\\.1|ponder-(neo)?forge|flywheel-(neo)?forge|registrate|embeddium|sodium-neoforge"))
            }
        }
    }
}
tasks.matching { it.name in listOf("compileJava", "compileTestJava", "processResources", "createMinecraftArtifacts") }.configureEach {
    dependsOn("stonecutterGenerate")
}
tasks.named("compileJava") { diagnosticSource?.let { dependsOn(it) } }
if (!railways) tasks.named("compileTestJava") { dependsOn("stonecutterGenerateTest") }
tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:unchecked", "-Xlint:varargs", "-Xlint:rawtypes", "-Xlint:cast"))
}
tasks.named<ProcessResources>("processResources") {
    val properties = mapOf("version" to project.version.toString(), "minecraft" to minecraft, "modId" to modId)
    inputs.properties(properties)
    filesMatching(listOf("META-INF/mods.toml", "META-INF/neoforge.mods.toml")) { expand(properties) }
    filesMatching("voxy_distant.mixins.json") { filter { line -> line.takeUnless { it.trimStart().startsWith("//") } } }
}

if (railways) {
    val distant = rootProject.project(":${project.name}")
    dependencies.add("compileOnly", files(distant.layout.buildDirectory.dir("classes/java/main")).builtBy("${distant.path}:compileJava"))
} else {
    val voxyJar = providers.gradleProperty("voxyJar").map(rootProject::file)
        .orElse(rootProject.file("../noxy/versions/${project.name}/build/" + if (loader == "forge")
            "devlibs/noxy-0.1.39+1.20.1-legacyforge-windows.jar" else "libs/noxy-0.1.39+1.21.1-neoforge-windows.jar"))
    extra["voxyJar"] = voxyJar
    dependencies {
        add("compileOnly", files(voxyJar))
        add("testImplementation", files(voxyJar))
        add("testImplementation", "org.junit.jupiter:junit-jupiter:5.11.4")
        add("testImplementation", "org.ow2.asm:asm-tree:9.7.1")
        add("testRuntimeOnly", "org.junit.platform:junit-platform-launcher")
        listOf("org.rocksdb:rocksdbjni:10.2.1", "com.github.luben:zstd-jni:1.5.7-6").forEach {
            add("implementation", it)
            add("jarJar", it)
        }
    }
    tasks.named<Test>("test") {
        useJUnitPlatform()
        workingDir = layout.buildDirectory.dir("test-runtime").get().asFile
        doFirst { workingDir.mkdirs() }
    }
    tasks.named<Jar>("jar") { archiveClassifier.set(platform) }
    // Only trim JarJar staging copies. Leave the original development dependencies intact.
    tasks.named("jarJar") {
        inputs.property("nativePlatform", platform)
        doLast {
            for ((name, keep) in nativeFiles) {
                val jar = outputs.files.asFileTree.files.single { it.name.startsWith("$name-") && it.extension == "jar" }.toPath()
                val temp = jar.resolveSibling(jar.fileName.toString() + ".tmp")
                ZipFile(jar.toFile()).use { source ->
                    keep.forEach { check(source.getEntry(it) != null) { "Missing native library: $jar!/$it" } }
                    ZipOutputStream(Files.newOutputStream(temp)).use { target ->
                        for (entry in source.entries().asSequence()) {
                            if (entry.name.substringAfterLast('.') in setOf("dll", "so", "dylib", "jnilib") && entry.name !in keep) continue
                            target.putNextEntry(ZipEntry(entry.name).also { it.time = entry.time })
                            source.getInputStream(entry).use { it.copyTo(target) }
                            target.closeEntry()
                        }
                    }
                }
                Files.move(temp, jar, StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }
}
