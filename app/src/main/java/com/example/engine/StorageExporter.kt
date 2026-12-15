package com.example.engine

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

object StorageExporter {

    fun getStagingDirectory(context: Context): File {
        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "downloads")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun createStagingFile(context: Context, fileName: String): File {
        val dir = getStagingDirectory(context)
        val safeName = HttpProbeClient.sanitizeFileName(fileName).ifBlank { "download.bin" }
        var candidate = File(dir, safeName)
        if (!candidate.exists()) return candidate

        val base = safeName.substringBeforeLast('.', safeName)
        val ext = safeName.substringAfterLast('.', "").let { if (it.isNotEmpty() && safeName.contains('.')) ".$it" else "" }
        var counter = 1
        while (candidate.exists()) {
            candidate = File(dir, "${base}_($counter)$ext")
            counter++
        }
        return candidate
    }

    /**
     * Publishes a completed staging file to public Downloads/Velo (or Downloads/Velo/<Category>)
     * via MediaStore on Android 10+ (zero broad storage permissions) using a fast 1 MB streaming
     * buffer, or exposes a FileProvider content URI on Android 7–9.
     */
    suspend fun publishCompletedFile(
        context: Context,
        stagingFile: File,
        fileName: String,
        mimeType: String,
        categorySubfolder: String? = null
    ): String? = withContext(Dispatchers.IO) {
        if (!stagingFile.exists()) return@withContext null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val resolver = context.contentResolver
                val cleanSubfolder = categorySubfolder
                    ?.trim()
                    ?.replace(Regex("[^a-zA-Z0-9 _-]"), "")
                    ?.takeIf { it.isNotBlank() && !it.equals("All", true) }
                val relativePath = if (cleanSubfolder != null) {
                    "${Environment.DIRECTORY_DOWNLOADS}/Velo/$cleanSubfolder"
                } else {
                    "${Environment.DIRECTORY_DOWNLOADS}/Velo"
                }

                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return@runCatching null

                // Prefer zero-copy FileChannel.transferTo when the ContentResolver exposes a FileOutputStream
                resolver.openOutputStream(uri)?.use { outStream ->
                    if (outStream is java.io.FileOutputStream) {
                        java.io.FileInputStream(stagingFile).channel.use { src ->
                            val dst = outStream.channel
                            var position = 0L
                            val size = src.size()
                            while (position < size) {
                                val moved = src.transferTo(position, (size - position).coerceAtMost(8L * 1024L * 1024L), dst)
                                if (moved <= 0L) break
                                position += moved
                            }
                        }
                    } else {
                        stagingFile.inputStream().use { inStream ->
                            inStream.copyTo(outStream, bufferSize = 1024 * 1024)
                        }
                    }
                }

                val finalizeValues = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(uri, finalizeValues, null, null)
                // Keep staging file removed once safely exported to MediaStore to avoid double storage usage
                stagingFile.delete()
                uri.toString()
            }.getOrNull() ?: getFileProviderUri(context, stagingFile)?.toString()
        } else {
            getFileProviderUri(context, stagingFile)?.toString()
        }
    }

    fun getFileProviderUri(context: Context, file: File): Uri? = runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrNull()

    fun buildOpenIntent(uriString: String, mimeType: String): Intent {
        val uri = Uri.parse(uriString)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType.ifBlank { "*/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun buildShareIntent(uriString: String, fileName: String, mimeType: String): Intent {
        val uri = Uri.parse(uriString)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType.ifBlank { "*/*" }
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, fileName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, "Share $fileName").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Safely deletes a completed exported file (MediaStore content:// URI or file:// path)
     * when the user explicitly chooses to remove both the download entry and its downloaded file.
     */
    fun deleteExportedFile(context: Context, uriString: String?): Boolean {
        if (uriString.isNullOrBlank()) return false
        return runCatching {
            val uri = Uri.parse(uriString)
            when (uri.scheme?.lowercase()) {
                "content" -> context.contentResolver.delete(uri, null, null) > 0
                "file" -> uri.path?.let { File(it).delete() } ?: false
                else -> File(uriString).delete()
            }
        }.getOrDefault(false)
    }
}
