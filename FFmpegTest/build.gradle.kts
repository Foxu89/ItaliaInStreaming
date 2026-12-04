import com.lagradost.cloudstream3.gradle.tasks.CompileDexTask
import java.io.File
import java.util.zip.ZipFile

version = 1

android {
    buildFeatures {
        buildConfig = true
    }
}

val ffmpegAar: Configuration by configurations.creating { isTransitive = false }
val ffmpegJars: Configuration by configurations.creating { isTransitive = false }

dependencies {
    ffmpegAar("dev.ffmpegkit-maintained:ffmpeg:8.1.7@aar")
    ffmpegJars("com.arthenica:smart-exception-java:0.2.1")
}

val ffmpegAbis = listOf("arm64-v8a", "armeabi-v7a")
val ffmpegRawDir = layout.projectDirectory.dir("src/main/res/raw")
val ffmpegClassesDir = layout.buildDirectory.dir("ffmpeg-classes")

val prepareFfmpeg by tasks.registering {
    inputs.files(ffmpegAar, ffmpegJars)
    outputs.dir(ffmpegRawDir)
    outputs.dir(ffmpegClassesDir)

    doLast {
        val rawDir = ffmpegRawDir.asFile.apply { deleteRecursively(); mkdirs() }
        val classesDir = ffmpegClassesDir.get().asFile.apply { deleteRecursively(); mkdirs() }
        val index = StringBuilder()

        ZipFile(ffmpegAar.singleFile).use { zip ->
            for (entry in zip.entries().asSequence()) {
                val parts = entry.name.split("/")
                when {
                    entry.name == "classes.jar" ->
                        zip.getInputStream(entry).use { it.copyTo(File(classesDir, "ffmpegkit.jar").outputStream()) }

                    parts.size == 3 && parts[0] == "jni" && parts[1] in ffmpegAbis && parts[2].endsWith(".so") -> {
                        val abiKey = parts[1].replace('-', '_').lowercase()
                        val libKey = parts[2].removeSuffix(".so").lowercase().replace(Regex("[^a-z0-9_]"), "_")
                        val resName = "ffmpeg_${abiKey}_$libKey"
                        zip.getInputStream(entry).use { it.copyTo(File(rawDir, "$resName.so").outputStream()) }
                        index.append("$abiKey|${parts[2]}|$resName\n")
                    }
                }
            }
        }

        ffmpegJars.files.forEach { it.copyTo(File(classesDir, it.name), overwrite = true) }
        File(rawDir, "ffmpeg_libs.txt").writeText(index.toString())
    }
}

tasks.matching { it.name == "preBuild" || it.name == "compileResources" }.configureEach {
    dependsOn(prepareFfmpeg)
}

tasks.matching { it.name == "compileDex" }.configureEach {
    dependsOn(prepareFfmpeg)
    if (this is CompileDexTask) {
        input.from(fileTree(ffmpegClassesDir) { include("*.jar") })
    }
}

cloudstream {
    description = "Prova tecnica: verifica se FFmpeg si può caricare dentro un plugin"
    authors = listOf("DieGon")

    /**
     * 0: Down, 1: Ok, 2: Slow, 3: Beta only
     */
    status = 3

    tvTypes = listOf("Others")

    requiresResources = true
    language = "it"
}
