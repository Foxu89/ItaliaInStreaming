import com.lagradost.cloudstream3.gradle.tasks.CompileDexTask
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

version = 1

android {
    buildFeatures {
        buildConfig = true
    }
}

abstract class PrepareFfmpeg : DefaultTask() {
    @get:InputFiles
    abstract val aar: ConfigurableFileCollection

    @get:InputFiles
    abstract val jars: ConfigurableFileCollection

    @get:Input
    abstract val abis: ListProperty<String>

    @get:OutputDirectory
    abstract val rawDir: DirectoryProperty

    @get:OutputDirectory
    abstract val classesDir: DirectoryProperty

    @TaskAction
    fun prepare() {
        val raw = rawDir.get().asFile.apply { deleteRecursively(); mkdirs() }
        val classes = classesDir.get().asFile.apply { deleteRecursively(); mkdirs() }
        val index = StringBuilder()

        for (aarFile in aar.files) {
            ZipFile(aarFile).use { zip ->
                for (entry in zip.entries().asSequence()) {
                    val parts = entry.name.split("/")
                    when {
                        entry.name == "classes.jar" ->
                            zip.getInputStream(entry).use { extractClasses(it, classes) }

                        parts.size == 3 && parts[0] == "jni" && parts[1] in abis.get() && parts[2].endsWith(".so") -> {
                            val abiKey = parts[1].replace('-', '_').lowercase()
                            val libKey = parts[2].removeSuffix(".so").lowercase().replace(Regex("[^a-z0-9_]"), "_")
                            val resName = "ffmpeg_${abiKey}_$libKey"
                            zip.getInputStream(entry).use { it.copyTo(File(raw, "$resName.so").outputStream()) }
                            index.append("$abiKey|${parts[2]}|$resName\n")
                        }
                    }
                }
            }
        }

        for (jar in jars.files) {
            jar.inputStream().use { extractClasses(it, classes) }
        }

        File(raw, "ffmpeg_libs.txt").writeText(index.toString())
    }

    private fun extractClasses(input: InputStream, target: File) {
        ZipInputStream(input).use { zip ->
            generateSequence { zip.nextEntry }.forEach { entry ->
                val name = entry.name
                val isClass = !entry.isDirectory && name.endsWith(".class") &&
                        !name.startsWith("META-INF/") && name != "module-info.class"
                if (isClass) {
                    val file = File(target, name).apply { parentFile.mkdirs() }
                    file.outputStream().use { zip.copyTo(it) }
                }
            }
        }
    }
}

val ffmpegAar: Configuration by configurations.creating { isTransitive = false }
val ffmpegJars: Configuration by configurations.creating

dependencies {
    ffmpegAar("dev.ffmpegkit-maintained:ffmpeg:8.1.7@aar")
    ffmpegJars("com.arthenica:smart-exception-java:0.2.1") {
        exclude(group = "org.jetbrains")
    }
}

val prepareFfmpeg by tasks.registering(PrepareFfmpeg::class) {
    aar.from(ffmpegAar)
    jars.from(ffmpegJars)
    abis.set(listOf("arm64-v8a", "armeabi-v7a"))
    rawDir.set(layout.projectDirectory.dir("src/main/res/raw"))
    classesDir.set(layout.buildDirectory.dir("ffmpeg-classes"))
}

tasks.matching { it.name == "preBuild" || it.name == "compileResources" }.configureEach {
    dependsOn(prepareFfmpeg)
}

tasks.matching { it.name == "compileDex" }.configureEach {
    dependsOn(prepareFfmpeg)
    if (this is CompileDexTask) {
        input.from(prepareFfmpeg.map { it.classesDir })
    }
}

cloudstream {
    description = "Scarica film ed episodi (anche HLS/m3u8) con FFmpeg dal menu Azioni di CloudStream"
    authors = listOf("DieGon")

    /**
     * 0: Down, 1: Ok, 2: Slow, 3: Beta only
     */
    status = 3

    tvTypes = listOf("Others")

    requiresResources = true
    language = "it"
}
