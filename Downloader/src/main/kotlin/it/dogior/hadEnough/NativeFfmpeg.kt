package it.dogior.hadEnough

import android.content.Context
import android.content.res.Resources
import android.os.Build
import java.io.File

/** Estrae le librerie native di FFmpeg dal plugin, le carica e espone l'esecuzione dei comandi. */
object NativeFfmpeg {
    private const val FFMPEG_KIT = "com.arthenica.ffmpegkit.FFmpegKit"

    class Result(val code: Int, val log: String)

    @Volatile
    var resources: Resources? = null

    private class Lib(val fileName: String, val resName: String)

    private var kit: Class<*>? = null

    @Synchronized
    fun prepare(context: Context) {
        if (kit != null) return
        val res = resources ?: error("Risorse del plugin non disponibili")
        val libs = findLibs(res)
        val dir = File(context.filesDir, "ffmpeg_libs").apply { mkdirs() }
        for (lib in libs) extract(res, lib, File(dir, lib.fileName))
        loadAll(libs, dir)
        kit = Class.forName(FFMPEG_KIT, true, NativeFfmpeg::class.java.classLoader)
    }

    /** Esegue FFmpeg e blocca finché non finisce. */
    fun execute(arguments: List<String>): Result {
        val ffmpeg = checkNotNull(kit) { "FFmpeg non inizializzato" }
        val array = arguments.toTypedArray()
        val session = try {
            ffmpeg.getMethod("executeWithArguments", Array<String>::class.java).invoke(null, array as Any)
        } catch (e: NoSuchMethodException) {
            ffmpeg.getMethod("execute", String::class.java).invoke(null, arguments.joinToString(" ") { quote(it) })
        }!!
        val returnCode = session.javaClass.getMethod("getReturnCode").invoke(session)
        val value = returnCode?.let { it.javaClass.getMethod("getValue").invoke(it) as? Int } ?: -1
        val output = session.javaClass.getMethod("getOutput").invoke(session) as? String
        return Result(value, output.orEmpty().trim().lines().takeLast(4).joinToString("\n"))
    }

    fun cancel() {
        val ffmpeg = kit ?: return
        runCatching { ffmpeg.getMethod("cancel").invoke(null) }
    }

    private fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"

    private fun findLibs(res: Resources): List<Lib> {
        val indexId = rawId(res, "ffmpeg_libs")
        check(indexId != 0) { "Elenco delle librerie FFmpeg non trovato nel plugin" }

        val entries = res.openRawResource(indexId).bufferedReader().readLines()
            .filter { it.isNotBlank() }
            .map { it.split("|") }

        for (abi in Build.SUPPORTED_ABIS) {
            val key = abi.replace('-', '_').lowercase()
            val matching = entries.filter { it[0] == key }
            if (matching.isNotEmpty()) return matching.map { Lib(it[1], it[2]) }
        }
        error("FFmpeg non supporta questo dispositivo (ABI: ${Build.SUPPORTED_ABIS.joinToString()})")
    }

    private fun extract(res: Resources, lib: Lib, target: File) {
        val id = rawId(res, lib.resName)
        val size = res.openRawResource(id).use { it.available().toLong() }
        if (target.exists() && target.length() == size) return

        target.setWritable(true)
        target.delete()
        res.openRawResource(id).use { input -> target.outputStream().use { input.copyTo(it) } }
        target.setReadOnly() // Android 14 rifiuta di caricare librerie scrivibili
    }

    private fun loadAll(libs: List<Lib>, dir: File) {
        var pending = libs
        val lastError = mutableMapOf<String, String>()
        repeat(libs.size) {
            if (pending.isEmpty()) return@repeat
            pending = pending.filter { lib ->
                try {
                    System.load(File(dir, lib.fileName).absolutePath)
                    false
                } catch (t: Throwable) {
                    lastError[lib.fileName] = t.message.orEmpty()
                    !t.message.orEmpty().contains("already opened")
                }
            }
        }
        check(pending.isEmpty()) {
            "Librerie FFmpeg non caricate: " + pending.joinToString { "${it.fileName} (${lastError[it.fileName]?.take(120)})" }
        }
    }

    private fun rawId(res: Resources, name: String) =
        res.getIdentifier(name, "raw", BuildConfig.LIBRARY_PACKAGE_NAME)
}
