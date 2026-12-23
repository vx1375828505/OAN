package com.ai.assistance.quro.plugin

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * [T-oao-plugin-system] Safe, read-only metadata reader and Zip-Slip-proof extractor
 * for `.oaoplugin` archives.
 *
 * Inspection NEVER writes extracted payload files to disk and NEVER executes any
 * script/HTML/code inside the archive.
 */
object PluginPackageReader {

    sealed class PackageInspection {
        data class Valid(
            val manifest: PluginManifest,
            val entryPaths: Set<String>,
            val sha256: String,
        ) : PackageInspection()

        data class Invalid(
            val fallbackName: String,
            val reasonCode: String,
            val reasonDetail: String,
            val summaryFallback: String = "",
        ) : PackageInspection()
    }

    fun inspectPackage(packageFile: File): PackageInspection {
        val fallbackName = fallbackDisplayName(packageFile.name)
        if (!PluginFormat.isSupportedFileName(packageFile.name)) {
            return PackageInspection.Invalid(
                fallbackName = fallbackName,
                reasonCode = "unsupported_extension",
                reasonDetail = "Unsupported package format: expected .${PluginFormat.EXTENSION}",
            )
        }
        if (!packageFile.isFile || packageFile.length() <= 0L) {
            return PackageInspection.Invalid(
                fallbackName = fallbackName,
                reasonCode = "missing_or_empty",
                reasonDetail = "Plugin package file is missing or empty.",
            )
        }
        if (packageFile.length() > PluginFormat.MAX_PACKAGE_BYTES) {
            return PackageInspection.Invalid(
                fallbackName = fallbackName,
                reasonCode = "package_too_large",
                reasonDetail = "Plugin package exceeds the maximum allowed size (32 MB).",
            )
        }

        val sha256 = runCatching { computeSha256(packageFile) }.getOrElse {
            return PackageInspection.Invalid(
                fallbackName = fallbackName,
                reasonCode = "read_error",
                reasonDetail = "Failed to read plugin package bytes.",
            )
        }

        val entryPaths = LinkedHashSet<String>()
        val seenFiles = HashSet<String>()
        val seenDirs = HashSet<String>()
        val explicitDirs = HashSet<String>()
        var manifestJson: String? = null
        var entryCount = 0
        var totalUncompressed = 0L

        val scanResult = runCatching {
            ZipInputStream(FileInputStream(packageFile)).use { zis ->
                val buffer = ByteArray(8 * 1024)
                var entry: ZipEntry? = zis.nextEntry
                while (entry != null) {
                    entryCount += 1
                    if (entryCount > PluginFormat.MAX_ZIP_ENTRIES) {
                        return PackageInspection.Invalid(
                            fallbackName = fallbackName,
                            reasonCode = "too_many_entries",
                            reasonDetail = "Plugin archive contains too many entries.",
                        )
                    }
                    val normalized = normalizeEntryPath(entry.name)
                        ?: return PackageInspection.Invalid(
                            fallbackName = fallbackName,
                            reasonCode = "unsafe_path",
                            reasonDetail = "Plugin archive contains an unsafe entry path: ${entry.name}",
                        )
                    val pathIssue = trackEntryPathCollision(
                        normalized = normalized,
                        isDirectory = entry.isDirectory,
                        seenFiles = seenFiles,
                        seenDirs = seenDirs,
                        explicitDirs = explicitDirs,
                    )
                    if (pathIssue != null) {
                        return PackageInspection.Invalid(
                            fallbackName = fallbackName,
                            reasonCode = pathIssue.first,
                            reasonDetail = pathIssue.second,
                        )
                    }
                    if (!entry.isDirectory) {
                        entryPaths += normalized
                        val isManifest = normalized == PluginFormat.MANIFEST_FILE
                        val manifestOut = if (isManifest) ByteArrayOutputStream() else null
                        var entryBytes = 0L
                        while (true) {
                            val read = zis.read(buffer)
                            if (read <= 0) break
                            entryBytes += read
                            totalUncompressed += read
                            if (totalUncompressed > PluginFormat.MAX_PACKAGE_BYTES) {
                                return PackageInspection.Invalid(
                                    fallbackName = fallbackName,
                                    reasonCode = "uncompressed_too_large",
                                    reasonDetail = "Plugin archive uncompressed size exceeds 32 MB.",
                                )
                            }
                            if (isManifest) {
                                if (entryBytes > PluginFormat.MAX_MANIFEST_BYTES) {
                                    return PackageInspection.Invalid(
                                        fallbackName = fallbackName,
                                        reasonCode = "manifest_too_large",
                                        reasonDetail = "manifest.json exceeds the maximum allowed size.",
                                    )
                                }
                                manifestOut?.write(buffer, 0, read)
                            }
                        }
                        if (isManifest && manifestOut != null) {
                            manifestJson = manifestOut.toString(Charsets.UTF_8.name())
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        }

        if (scanResult.isFailure) {
            return PackageInspection.Invalid(
                fallbackName = fallbackName,
                reasonCode = "corrupt_archive",
                reasonDetail = "Plugin archive is corrupted or not a valid ZIP package.",
            )
        }

        if (entryCount == 0) {
            return PackageInspection.Invalid(
                fallbackName = fallbackName,
                reasonCode = "empty_archive",
                reasonDetail = "Plugin archive is empty or not a valid ZIP package.",
            )
        }

        val rawManifest = manifestJson
            ?: return PackageInspection.Invalid(
                fallbackName = fallbackName,
                reasonCode = "missing_manifest",
                reasonDetail = "Plugin package is missing manifest.json.",
            )

        val manifest = runCatching { PluginManifest.fromJson(rawManifest) }.getOrElse {
            return PackageInspection.Invalid(
                fallbackName = fallbackName,
                reasonCode = "invalid_manifest",
                reasonDetail = "manifest.json is malformed or unreadable.",
            )
        }

        return PackageInspection.Valid(
            manifest = manifest,
            entryPaths = entryPaths,
            sha256 = sha256,
        )
    }

    /**
     * Extract a previously validated `.oaoplugin` archive into [targetDir].
     * Enforces canonical path containment, duplicate-entry rejection, and file/dir collision checks.
     */
    fun extractValidatedPackage(packageFile: File, targetDir: File) {
        if (targetDir.exists()) targetDir.deleteRecursively()
        check(targetDir.mkdirs()) { "Failed to create plugin install directory: ${targetDir.absolutePath}" }

        val targetRoot = targetDir.canonicalFile
        val targetPrefix = targetRoot.path + File.separator
        val seenFiles = HashSet<String>()
        val seenDirs = HashSet<String>()
        val explicitDirs = HashSet<String>()
        var totalWritten = 0L
        var entryCount = 0
        val buffer = ByteArray(8 * 1024)

        try {
            ZipInputStream(FileInputStream(packageFile)).use { zis ->
                var entry: ZipEntry? = zis.nextEntry
                while (entry != null) {
                    entryCount += 1
                    require(entryCount <= PluginFormat.MAX_ZIP_ENTRIES) { "Too many archive entries" }
                    val normalized = normalizeEntryPath(entry.name)
                        ?: throw SecurityException("Unsafe path in plugin package: ${entry.name}")
                    val pathIssue = trackEntryPathCollision(
                        normalized = normalized,
                        isDirectory = entry.isDirectory,
                        seenFiles = seenFiles,
                        seenDirs = seenDirs,
                        explicitDirs = explicitDirs,
                    )
                    if (pathIssue != null) {
                        throw SecurityException("${pathIssue.first}: ${pathIssue.second}")
                    }
                    val outFile = File(targetRoot, normalized).canonicalFile
                    if (outFile.path != targetRoot.path && !outFile.path.startsWith(targetPrefix)) {
                        throw SecurityException("Zip-Slip blocked: ${entry.name}")
                    }
                    if (entry.isDirectory) {
                        if (outFile.isFile) {
                            throw SecurityException("Directory entry collides with file: $normalized")
                        }
                        outFile.mkdirs()
                    } else {
                        if (outFile.isDirectory) {
                            throw SecurityException("File entry collides with directory: $normalized")
                        }
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            while (true) {
                                val read = zis.read(buffer)
                                if (read <= 0) break
                                totalWritten += read
                                require(totalWritten <= PluginFormat.MAX_PACKAGE_BYTES) {
                                    "Plugin package exceeds extracted size limit"
                                }
                                fos.write(buffer, 0, read)
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        } catch (t: Throwable) {
            targetDir.deleteRecursively()
            throw t
        }
    }

    private fun trackEntryPathCollision(
        normalized: String,
        isDirectory: Boolean,
        seenFiles: MutableSet<String>,
        seenDirs: MutableSet<String>,
        explicitDirs: MutableSet<String>,
    ): Pair<String, String>? {
        val parts = normalized.split('/')
        // Every parent prefix must not collide with an existing regular file.
        if (parts.size > 1) {
            val prefixBuilder = StringBuilder()
            for (i in 0 until parts.size - 1) {
                if (i > 0) prefixBuilder.append('/')
                prefixBuilder.append(parts[i])
                val ancestor = prefixBuilder.toString()
                if (ancestor in seenFiles) {
                    return "path_conflict" to "Plugin archive has file/directory collision at '$ancestor'"
                }
                seenDirs += ancestor
            }
        }

        return if (isDirectory) {
            if (normalized in seenFiles) {
                "path_conflict" to "Plugin archive directory entry collides with file '$normalized'"
            } else if (!explicitDirs.add(normalized)) {
                "duplicate_entry" to "Plugin archive contains duplicate directory entry '$normalized'"
            } else {
                seenDirs += normalized
                null
            }
        } else {
            if (normalized in seenDirs) {
                "path_conflict" to "Plugin archive file entry collides with directory '$normalized'"
            } else if (!seenFiles.add(normalized)) {
                "duplicate_entry" to "Plugin archive contains duplicate entry '$normalized'"
            } else {
                null
            }
        }
    }

    internal fun normalizeEntryPath(rawPath: String): String? {
        if (rawPath.isBlank() || rawPath.contains('\\') || rawPath.contains('\u0000')) return null
        val trimmed = rawPath.trim()
        if (trimmed.startsWith("/") || trimmed.matches(Regex("^[a-zA-Z]:.*"))) return null
        val segments = trimmed.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.isEmpty()) return null
        if (segments.any { it == ".." }) return null
        return segments.joinToString("/")
    }

    fun fallbackDisplayName(fileName: String): String {
        val base = fileName.trim()
        return if (base.lowercase().endsWith(PluginFormat.EXTENSION_DOT)) {
            base.dropLast(PluginFormat.EXTENSION_DOT.length).ifBlank { base }
        } else {
            base.ifBlank { "plugin" }
        }
    }

    fun computeSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                md.update(buf, 0, read)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
