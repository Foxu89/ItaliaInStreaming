package it.dogior.hadEnough

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException

/** Copia il file finito nella cartella Download/CloudStream del telefono. */
object MediaSaver {
    private const val FOLDER = "CloudStream"

    fun save(context: Context, file: File, title: String): Uri {
        val extension = file.extension.ifEmpty { "mp4" }
        val name = "${safeName(title)}.$extension"
        val mime = when (extension) {
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "ts" -> "video/mp2t"
            else -> "video/$extension"
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) saveScoped(context, file, name, mime)
        else saveLegacy(context, file, name, mime)
    }

    private fun saveScoped(context: Context, file: File, name: String, mime: String): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Impossibile creare il file in Download")
        try {
            val output = resolver.openOutputStream(uri) ?: throw IOException("Impossibile scrivere in Download")
            output.use { out -> file.inputStream().use { it.copyTo(out, 256 * 1024) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            throw t
        }
        return uri
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(context: Context, file: File, name: String, mime: String): Uri {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER)
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Impossibile creare la cartella ${dir.path}")
        val target = uniqueFile(dir, name)
        file.inputStream().use { input -> target.outputStream().use { input.copyTo(it, 256 * 1024) } }
        MediaScannerConnection.scanFile(context, arrayOf(target.path), arrayOf(mime), null)
        return Uri.fromFile(target)
    }

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        var counter = 1
        while (candidate.exists()) {
            candidate = File(dir, "${name.substringBeforeLast('.')} ($counter).${name.substringAfterLast('.')}")
            counter++
        }
        return candidate
    }

    internal fun safeName(title: String): String =
        title.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_")
            .replace(Regex("\\s+"), " ")
            .trim().trim('.')
            .take(120)
            .ifEmpty { "video" }
}
