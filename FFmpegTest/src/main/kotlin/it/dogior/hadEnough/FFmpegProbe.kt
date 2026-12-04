package it.dogior.hadEnough

import android.content.Context
import android.content.res.Resources
import android.os.Build
import java.io.File

object FFmpegProbe {
    private const val FFMPEG_KIT = "com.arthenica.ffmpegkit.FFmpegKit"

    private class Lib(val fileName: String, val resName: String)

    fun run(context: Context, resources: Resources?): String {
        if (resources == null) return "Risorse del plugin non disponibili"

        val report = StringBuilder()
        report.line("ABI del telefono: ${Build.SUPPORTED_ABIS.joinToString()}")
        report.line("Android: ${Build.VERSION.SDK_INT}")

        val libs = findLibs(resources, report) ?: return report.toString()
        val dir = extract(context, resources, libs)
        report.line("Estratti ${libs.size} file in ${dir.name}")

        val failed = loadAll(libs, dir, report)
        report.line(if (failed.isEmpty()) "Caricate tutte le librerie" else "Non caricate: ${failed.joinToString()}")

        report.line("")
        probeFfmpegKit(report)
        return report.toString()
    }

    private fun findLibs(resources: Resources, report: StringBuilder): List<Lib>? {
        val indexId = rawId(resources, "ffmpeg_libs")
        if (indexId == 0) {
            report.line("ERRORE: elenco delle librerie non trovato nel plugin")
            return null
        }

        val entries = resources.openRawResource(indexId).bufferedReader().readLines()
            .filter { it.isNotBlank() }
            .map { it.split("|") }

        for (abi in Build.SUPPORTED_ABIS) {
            val abiKey = abi.replace('-', '_').lowercase()
            val matching = entries.filter { it[0] == abiKey }
            if (matching.isNotEmpty()) {
                report.line("ABI usata: $abi")
                return matching.map { Lib(it[1], it[2]) }
            }
        }

        report.line("ERRORE: nessuna libreria per queste ABI (nel plugin: ${entries.map { it[0] }.distinct()})")
        return null
    }

    private fun extract(context: Context, resources: Resources, libs: List<Lib>): File {
        val dir = File(context.filesDir, "ffmpeg_probe").apply {
            deleteRecursively()
            mkdirs()
        }
        for (lib in libs) {
            val target = File(dir, lib.fileName)
            resources.openRawResource(rawId(resources, lib.resName)).use { input ->
                target.outputStream().use { input.copyTo(it) }
            }
            target.setReadOnly()
        }
        return dir
    }

    private fun loadAll(libs: List<Lib>, dir: File, report: StringBuilder): List<String> {
        var pending = libs
        val lastError = mutableMapOf<String, String>()

        repeat(libs.size) {
            if (pending.isEmpty()) return@repeat
            pending = pending.filter { lib ->
                try {
                    System.load(File(dir, lib.fileName).absolutePath)
                    false
                } catch (t: Throwable) {
                    lastError.putIfAbsent(lib.fileName, "${t.javaClass.simpleName}: ${t.message.orEmpty()}")
                    true
                }
            }
        }

        pending.forEach { report.line("  ${it.fileName}: ${lastError[it.fileName]?.take(300)}") }
        return pending.map { it.fileName }
    }

    private fun probeFfmpegKit(report: StringBuilder) {
        val kit = try {
            Class.forName(FFMPEG_KIT, true, FFmpegProbe::class.java.classLoader)
        } catch (t: Throwable) {
            report.line("Classe FFmpegKit non caricabile:\n${t.stackTraceToString().take(900)}")
            return
        }

        val version = execute(kit, "-version", report) ?: return
        report.line(version.lines().take(2).joinToString("\n"))
        report.line("TLS/https: " + availability(kit, "-protocols", "https", report))
        report.line("Demuxer HLS: " + availability(kit, "-demuxers", "hls", report))
        report.line("Muxer MP4: " + availability(kit, "-muxers", "mp4", report))
        report.line("AAC: " + availability(kit, "-decoders", "aac", report))
        report.line("Configurazione: " + version.lines().firstOrNull { it.startsWith("configuration:") }?.take(400))
    }

    private fun availability(kit: Class<*>, arguments: String, word: String, report: StringBuilder): String {
        val output = execute(kit, arguments, report) ?: return "errore"
        val found = output.lines().any { line -> line.trim().split(Regex("\\s+")).contains(word) }
        return if (found) "SI" else "NO"
    }

    private fun execute(kit: Class<*>, arguments: String, report: StringBuilder): String? = try {
        val session = kit.getMethod("execute", String::class.java).invoke(null, arguments)!!
        val output = session.javaClass.getMethod("getOutput").invoke(session) as? String
        val returnCode = session.javaClass.getMethod("getReturnCode").invoke(session)
        if (output.isNullOrBlank()) report.line("Nessun output da \"$arguments\" (codice $returnCode)")
        output
    } catch (t: Throwable) {
        report.line("ERRORE eseguendo \"$arguments\":\n${(t.cause ?: t).stackTraceToString().take(900)}")
        null
    }

    private fun rawId(resources: Resources, name: String) =
        resources.getIdentifier(name, "raw", BuildConfig.LIBRARY_PACKAGE_NAME)

    private fun StringBuilder.line(text: String) = appendLine(text)
}
