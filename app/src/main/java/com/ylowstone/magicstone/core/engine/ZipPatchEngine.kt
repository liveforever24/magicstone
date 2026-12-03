package com.ylowstone.magicstone.core.engine

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

data class ZipPatchEntry(
    val rawPath: String,
    val bytes: ByteArray,
    val isExecutable: Boolean = false
) {
    val sizeBytes: Int get() = bytes.size

    fun resolvedPath(stripPrefix: String?): String {
        if (stripPrefix.isNullOrBlank()) return rawPath
        val prefix = "$stripPrefix/"
        return if (rawPath.startsWith(prefix)) rawPath.removePrefix(prefix) else rawPath
    }
}

data class ParsedZipPatch(
    val zipFileName: String,
    val entries: List<ZipPatchEntry>,
    val detectedWrapperFolder: String?,
    val totalBytes: Long
) {
    fun effectivePaths(stripWrapper: Boolean): List<String> {
        val prefix = if (stripWrapper) detectedWrapperFolder else null
        return entries.map { it.resolvedPath(prefix) }
    }

    fun isBackendOrDocsOnly(stripWrapper: Boolean): Boolean {
        val paths = effectivePaths(stripWrapper)
        if (paths.isEmpty()) return false
        return paths.all { ZipPatchEngine.isIgnoredByAndroidCi(it) }
    }
}

object ZipPatchEngine {

    private const val MAX_TOTAL_BYTES: Long = 25L * 1024L * 1024L
    private const val MAX_SINGLE_FILE_BYTES: Int = 10 * 1024 * 1024
    private const val MAX_ENTRY_COUNT: Int = 350

    private val KNOWN_REPO_ROOTS = setOf(
        "app", "api", "lib", "public", "docs", "gradle", ".github", "src"
    )

    fun isIgnoredByAndroidCi(repoPath: String): Boolean {
        val p = repoPath.trim().trimStart('/')
        return p.startsWith("api/") ||
            p.startsWith("lib/") ||
            p.startsWith("public/") ||
            p.startsWith("docs/") ||
            p.equals("vercel.json", ignoreCase = true) ||
            p.endsWith(".md", ignoreCase = true)
    }

    fun extractInMemory(
        zipFileName: String,
        inputStream: InputStream
    ): Result<ParsedZipPatch> = runCatching {
        val entries = mutableListOf<ZipPatchEntry>()
        val seenPaths = HashSet<String>()
        var totalBytes = 0L

        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val normalized = sanitizeZipPath(entry.name)
                    if (normalized != null && normalized !in seenPaths) {
                        require(entries.size < MAX_ENTRY_COUNT) {
                            "ZIP terlalu banyak file (maks $MAX_ENTRY_COUNT file per patch)."
                        }
                        val bytes = readBounded(zis, MAX_SINGLE_FILE_BYTES)
                        totalBytes += bytes.size
                        require(totalBytes <= MAX_TOTAL_BYTES) {
                            "Ukuran total isi ZIP melebihi batas aman 25 MB."
                        }
                        seenPaths.add(normalized)
                        entries.add(
                            ZipPatchEntry(
                                rawPath = normalized,
                                bytes = bytes,
                                isExecutable = normalized.endsWith(".sh") || normalized.endsWith("gradlew")
                            )
                        )
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        require(entries.isNotEmpty()) {
            "File ZIP kosong atau tidak mengandung file patch yang valid."
        }

        val sorted = entries.sortedBy { it.rawPath }
        val wrapper = detectWrapperFolder(sorted.map { it.rawPath })

        ParsedZipPatch(
            zipFileName = zipFileName,
            entries = sorted,
            detectedWrapperFolder = wrapper,
            totalBytes = totalBytes
        )
    }

    private fun sanitizeZipPath(rawName: String): String? {
        val cleaned = rawName.replace('\\', '/').trim().trimStart('/')
        if (cleaned.isEmpty()) return null
        if (cleaned.startsWith("__MACOSX/") || cleaned.endsWith("/.DS_Store") || cleaned == ".DS_Store") {
            return null
        }
        if (cleaned.startsWith(".git/") || cleaned == ".git") return null

        val segments = cleaned.split('/')
        for (seg in segments) {
            if (seg.isEmpty() || seg == "." || seg == "..") {
                error("Keamanan Zip-Slip: path tidak valid '$rawName'")
            }
        }
        return segments.joinToString("/")
    }

    private fun detectWrapperFolder(paths: List<String>): String? {
        if (paths.isEmpty()) return null
        val topDirs = HashSet<String>()
        for (p in paths) {
            val slash = p.indexOf('/')
            if (slash <= 0) return null
            topDirs.add(p.substring(0, slash))
            if (topDirs.size > 1) return null
        }
        val only = topDirs.firstOrNull() ?: return null
        return if (only in KNOWN_REPO_ROOTS) null else only
    }

    private fun readBounded(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            require(total <= maxBytes) {
                "Salah satu file di dalam ZIP melebihi batas 10 MB."
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    fun formatSize(bytes: Long): String {
        return when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> "${"%.1f".format(bytes / 1024.0)} KB"
            else -> "${"%.2f".format(bytes / (1024.0 * 1024.0))} MB"
        }
    }
}
