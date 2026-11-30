plugins { id("net.neoforged.moddev") version "2.0.141" }

apply(from = rootProject.file("build.common.gradle.kts"))
val railways = path.startsWith(":railways-compat:")

neoForge {
    version = (property("loaderVersion") as String)
    mods {
        register(if (railways) "noxy_railways_compat" else "voxy_distant") { sourceSet(sourceSets.main.get()) }
    }
}

val createJar = providers.gradleProperty("createJar").map(rootProject::file)
val createLibraries = listOf(
    "flywheel-neoforge-1.21.1-1.0.6.jar", "ponder-neoforge-1.0.82+mc1.21.1.jar", "Registrate-MC1.21-1.3.0+67.jar"
)
repositories {
    exclusiveContent {
        forRepository { maven("https://maven.caffeinemc.net/releases") { name = "CaffeineMC" } }
        filter { includeGroup("net.caffeinemc") }
    }
}
if (!createJar.isPresent) repositories {
    exclusiveContent {
        forRepository { maven("https://maven.createmod.net") { name = "CreateNeoForge" } }
        filter { listOf("com.simibubi.create", "dev.engine-room.flywheel", "net.createmod.ponder").forEach { includeGroup(it) } }
    }
    exclusiveContent {
        forRepository { maven("https://maven.ithundxr.dev/snapshots") { name = "RegistrateNeoForge" } }
        filter { includeModule("com.tterrag.registrate", "Registrate") }
    }
}

dependencies {
    if (!railways) compileOnly("net.caffeinemc:sodium-neoforge-mod:0.8.13+mc1.21.1") { isTransitive = false }
    if (createJar.isPresent) {
        val unpack = tasks.register<Sync>("extractCreateCompileLibraries") {
            from(createJar.map { zipTree(it) })
            include(createLibraries.map { "META-INF/jarjar/$it" })
            into(layout.buildDirectory.dir("create-compile-libraries"))
        }
        compileOnly(files(createJar, unpack.map { it.destinationDir }.map(::fileTree)).builtBy(unpack))
    } else {
        compileOnly("com.simibubi.create:create-1.21.1:6.0.10-281:slim") { isTransitive = false }
        compileOnly("dev.engine-room.flywheel:flywheel-neoforge-1.21.1:1.0.6") { isTransitive = false }
        compileOnly("net.createmod.ponder:ponder-neoforge:1.0.82+mc1.21.1") { isTransitive = false }
        compileOnly("com.tterrag.registrate:Registrate:MC1.21-1.3.0+67") { isTransitive = false }
    }
    if (railways) {
        compileOnly(files(providers.gradleProperty("railwaysJar").map(rootProject::file).orElse(
            rootProject.file("../.upstream/railways-1.21.1/railways-0.3.0-beta.2+neoforge-mc1.21.1.jar"))))
    }
}

if (!railways) tasks.register("writeMixinClasspath") {
    dependsOn("classes")
    val classpath = configurations.compileClasspath.get() + configurations.runtimeClasspath.get()
    inputs.files(classpath)
    val pathFile = layout.buildDirectory.file("mixin-classpath.txt")
    outputs.file(pathFile)
    doLast { pathFile.get().asFile.writeText(classpath.asPath) }
}
