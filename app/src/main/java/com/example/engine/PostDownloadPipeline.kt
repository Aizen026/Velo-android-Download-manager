package com.example.engine

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URI
import java.util.zip.ZipInputStream

data class ZipExtractResult(
    val outputDir: File,
    val extractedFileCount: Int,
    val totalExtractedBytes: Long
)

sealed interface HtmlGateOutcome {
    data class RedirectUrl(val resolvedUrl: String, val reason: String) : HtmlGateOutcome
    data class BotChallenge(val reason: String) : HtmlGateOutcome
    data object NotHtmlGate : HtmlGateOutcome
}

/**
 * Post-download automation (Zip-Slip-safe ZIP archive extraction) and lightweight
 * HTML redirect/challenge page unwrapping.
 */
object PostDownloadPipeline {
    private const val MAX_EXTRACTED_ENTRIES = 2_000
    private const val MAX_EXTRACTED_BYTES = 2L * 1024L * 1024L * 1024L // 2 GB safety cap

    suspend fun extractZipSafely(
        context: Context,
        sourceZip: File,
        archiveDisplayName: String
    ): Result<ZipExtractResult> = withContext(Dispatchers.IO) {
        runCatching {
            require(sourceZip.exists() && sourceZip.length() > 0L) {
                "Archive file not found or empty"
            }
            val baseRoot = File(context.getExternalFilesDir(null) ?: context.filesDir, "extracted")
            if (!baseRoot.exists()) baseRoot.mkdirs()

            val cleanBaseName = archiveDisplayName
                .substringBeforeLast('.')
                .replace(Regex("[^a-zA-Z0-9._ -]"), "_")
                .trim()
                .ifBlank { "archive_${System.currentTimeMillis()}" }
                .take(80)

            var targetDir = File(baseRoot, cleanBaseName)
            var suffix = 1
            while (targetDir.exists()) {
                targetDir = File(baseRoot, "${cleanBaseName}_$suffix")
                suffix++
            }
            require(targetDir.mkdirs()) { "Unable to create extraction directory" }

            val canonicalRootPath = targetDir.canonicalPath + File.separator
            val buffer = ByteArray(128 * 1024)
            var extractedCount = 0
            var totalBytes = 0L

            ZipInputStream(BufferedInputStream(FileInputStream(sourceZip), 128 * 1024)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (extractedCount >= MAX_EXTRACTED_ENTRIES) {
                        throw IllegalStateException("Archive exceeds safe entry limit ($MAX_EXTRACTED_ENTRIES)")
                    }
                    val destFile = File(targetDir, entry.name)
                    val canonicalDest = destFile.canonicalPath
                    // Strict Zip-Slip protection
                    if (!canonicalDest.startsWith(canonicalRootPath)) {
                        throw SecurityException("Blocked unsafe archive path entry: ${entry.name}")
                    }
                    if (entry.isDirectory) {
                        destFile.mkdirs()
                    } else {
                        destFile.parentFile?.mkdirs()
                        BufferedOutputStream(FileOutputStream(destFile), 128 * 1024).use { out ->
                            while (true) {
                                val read = zis.read(buffer)
                                if (read == -1) break
                                totalBytes += read
                                if (totalBytes > MAX_EXTRACTED_BYTES) {
                                    throw IllegalStateException("Archive exceeds safe uncompressed size cap")
                                }
                                out.write(buffer, 0, read)
                            }
                        }
                        extractedCount++
                    }
                    zis.closeEntry()
                }
            }

            ZipExtractResult(
                outputDir = targetDir,
                extractedFileCount = extractedCount,
                totalExtractedBytes = totalBytes
            )
        }
    }
}

object ChallengeResolver {
    private val metaRefreshRegex = Regex(
        """<meta[^>]*http-equiv\s*=\s*["']?refresh["']?[^>]*content\s*=\s*["'][^"']*url\s*=\s*([^"';\s>]+)""",
        setOf(RegexOption.IGNORE_CASE)
    )
    private val jsLocationRegex = Regex(
        """(?:window\.location(?:\.href)?|location\.replace)\s*(?:=|\()\s*["']([^"']+)["']""",
        setOf(RegexOption.IGNORE_CASE)
    )
    private val directDownloadHrefRegex = Regex(
        """<a[^>]*href\s*=\s*["']([^"']+\.(?:apk|zip|rar|7z|mp4|mkv|mp3|pdf|iso|bin|dmg|exe|tar\.gz|tgz)(?:\?[^"']*)?)["']""",
        setOf(RegexOption.IGNORE_CASE)
    )

    fun inspectHtmlRedirect(htmlSnippet: String, baseUrl: String): HtmlGateOutcome {
        if (htmlSnippet.isBlank()) return HtmlGateOutcome.NotHtmlGate
        val lower = htmlSnippet.lowercase()

        if (lower.contains("cf-browser-verification") ||
            lower.contains("challenge-platform") ||
            lower.contains("just a moment...") ||
            lower.contains("attention required! | cloudflare") ||
            lower.contains("hcaptcha") ||
            lower.contains("g-recaptcha")
        ) {
            return HtmlGateOutcome.BotChallenge(
                "Anti-bot verification detected — open this page in Grabber to complete verification and sync cookies."
            )
        }

        metaRefreshRegex.find(htmlSnippet)?.groupValues?.getOrNull(1)?.let { raw ->
            resolveRelative(baseUrl, raw)?.let { resolved ->
                return HtmlGateOutcome.RedirectUrl(resolved, "Unwrapped HTML meta-refresh redirect")
            }
        }

        jsLocationRegex.find(htmlSnippet)?.groupValues?.getOrNull(1)?.let { raw ->
            if (!raw.startsWith("javascript:", ignoreCase = true) && !raw.startsWith("#")) {
                resolveRelative(baseUrl, raw)?.let { resolved ->
                    return HtmlGateOutcome.RedirectUrl(resolved, "Unwrapped JavaScript redirect link")
                }
            }
        }

        directDownloadHrefRegex.find(htmlSnippet)?.groupValues?.getOrNull(1)?.let { raw ->
            resolveRelative(baseUrl, raw)?.let { resolved ->
                return HtmlGateOutcome.RedirectUrl(resolved, "Extracted direct file link from download page")
            }
        }

        return HtmlGateOutcome.NotHtmlGate
    }

    private fun resolveRelative(baseUrl: String, candidate: String): String? {
        val cleaned = candidate.trim().replace("&amp;", "&")
        if (cleaned.isBlank()) return null
        return runCatching {
            val resolved = URI(baseUrl).resolve(cleaned).toString()
            if (resolved.startsWith("http://", true) || resolved.startsWith("https://", true)) {
                resolved
            } else {
                null
            }
        }.getOrNull()
    }
}
