package cn.ellerotta.ktproto.build.rust

import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.ProviderFactory
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.testing.Test
import org.gradle.process.ExecOperations
import java.io.File
import javax.inject.Inject

/** the crate of the native crypto library, relative to the root of the ktproto build */
const val NATIVE_CRATE: String = "ktproto-crypto/src/main/rust"

/** the library's name: `libktproto.so` on android */
const val NATIVE_LIBRARY: String = "ktproto"

/** the android abis the library ships for, with their rust targets and the ndk clang that links each */
val ANDROID_TARGETS: Map<String, Pair<String, String>> = linkedMapOf(
    "arm64-v8a" to ("aarch64-linux-android" to "aarch64-linux-android"),
    "armeabi-v7a" to ("armv7-linux-androideabi" to "armv7a-linux-androideabi"),
    "x86_64" to ("x86_64-linux-android" to "x86_64-linux-android"),
    "x86" to ("i686-linux-android" to "i686-linux-android"),
)

/**
 * builds the rust crate of the native crypto library with cargo (release profile, locked dependencies): for the host
 * when [abis] is empty, the library alone in [outputDirectory]; otherwise for each android abi, linked by the ndk's
 * clang, as `<abi>/libktproto.so` in [outputDirectory], the layout of jniLibs
 */
abstract class CargoBuildTask : DefaultTask() {
    /** the crate's files: Cargo.toml, Cargo.lock and the sources */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    /** the directory of Cargo.toml */
    @get:Internal
    abstract val crate: DirectoryProperty

    /** the cargo executable */
    @get:Input
    abstract val cargo: Property<String>

    /** android abis to build, none for the host */
    @get:Input
    abstract val abis: ListProperty<String>

    /** the ndk that links the android builds */
    @get:Internal
    abstract val ndk: DirectoryProperty

    /** the api level the android builds link against */
    @get:Input
    abstract val minSdk: Property<Int>

    /** cargo's target directory, under the module's build directory */
    @get:Internal
    abstract val targetDirectory: DirectoryProperty

    /** the libraries (replaced on every run) */
    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @get:Inject
    abstract val exec: ExecOperations

    init {
        abis.convention(emptyList())
        minSdk.convention(31)
    }

    @TaskAction
    fun build() {
        val out = outputDirectory.get().asFile
        out.deleteRecursively()
        out.mkdirs()
        val target = targetDirectory.get().asFile
        if (abis.get().isEmpty()) {
            cargoBuild(null, emptyMap())
            val name = System.mapLibraryName(NATIVE_LIBRARY)
            target.resolve("release/$name").copyTo(out.resolve(name))
            return
        }
        val bin = ndk.get().asFile.resolve("toolchains/llvm/prebuilt/${ndkHostTag()}/bin")
        for (abi in abis.get()) {
            val (rust, clang) = ANDROID_TARGETS[abi] ?: error("no rust target for the abi $abi")
            val variable = rust.uppercase().replace('-', '_')
            val linker = bin.resolve("$clang${minSdk.get()}-clang" + if (isWindows()) ".cmd" else "")
            check(linker.isFile) { "the ndk at ${ndk.get().asFile} has no $linker: install the ndk the build names" }
            cargoBuild(
                rust,
                mapOf(
                    "CARGO_TARGET_${variable}_LINKER" to linker.path,
                    // 16 kb pages, which android 15 devices may use
                    "CARGO_TARGET_${variable}_RUSTFLAGS" to "-C link-arg=-Wl,-z,max-page-size=16384",
                ),
            )
            val name = "lib$NATIVE_LIBRARY.so"
            target.resolve("$rust/release/$name").copyTo(out.resolve("$abi/$name"))
        }
    }

    private fun cargoBuild(rustTarget: String?, environment: Map<String, String>) {
        exec.exec {
            executable = cargo.get()
            args("build", "--release", "--locked", "--lib", "--manifest-path", crate.get().file("Cargo.toml").asFile.path)
            args("--target-dir", targetDirectory.get().asFile.path)
            if (rustTarget != null) args("--target", rustTarget)
            environment(environment)
        }
    }

    private fun ndkHostTag(): String = when {
        System.getProperty("os.name").startsWith("Mac") -> "darwin-x86_64"
        isWindows() -> "windows-x86_64"
        else -> "linux-x86_64"
    }

    private fun isWindows() = System.getProperty("os.name").startsWith("Windows")
}

/** cargo from `-Pcargo`, then `$CARGO`, then rustup's `~/.cargo/bin/cargo`, then the path */
fun cargoCommand(providers: ProviderFactory): String =
    providers.gradleProperty("cargo").orNull
        ?: providers.environmentVariable("CARGO").orNull
        ?: File(System.getProperty("user.home"), ".cargo/bin/cargo").takeIf { it.isFile }?.path
        ?: "cargo"

/** the host build of the library that jvm tests load, made by `:ktproto-crypto:cargoHost` */
fun Project.hostNativeLibrary(): File =
    rootDir.resolve("ktproto-crypto/build/rustHost/" + System.mapLibraryName(NATIVE_LIBRARY))

/** lets the tests of this module load the host build of the native library (`-Dktproto.native.library`) */
fun Project.testsLoadHostNativeLibrary() {
    val library = hostNativeLibrary()
    tasks.withType(Test::class.java).configureEach {
        dependsOn(":ktproto-crypto:cargoHost")
        inputs.file(library).withPathSensitivity(PathSensitivity.NONE).withPropertyName("nativeLibrary")
        systemProperty("ktproto.native.library", library.path)
    }
}
