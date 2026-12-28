package com.macdroid.core

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

class FileStreamer(private val context: Context) {
    companion object {
        const val CHUNK_SIZE = 1024 * 1024
        const val MAX_FILE_SIZE = 10L * 1024 * 1024 * 1024 // 10 GB limit

        fun sanitizeFilename(name: String): String {
            // Prevent path traversal attacks
            var clean = File(name).name
            clean = clean.replace("..", "").replace("/", "").replace("\\", "")
            // Keep names in any language; replace only what file systems reject, control
            // characters and the invisible marks that can disguise a file's real extension.
            clean = clean.replace(Regex("[\\p{Cntrl}<>:\"|?*\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]"), "_").trim()
            clean = shorten(clean)
            if (clean.isBlank()) {
                clean = "received_file_${System.currentTimeMillis()}"
            }
            return clean
        }

        /** File systems stop at 255 bytes; leave room for a " (2)" suffix and keep the extension. */
        private fun shorten(name: String): String {
            if (name.toByteArray(Charsets.UTF_8).size <= 200) return name
            val ext = name.substringAfterLast('.', "").take(16).let { if (it.isEmpty() || it == name) "" else ".$it" }
            var base = name.removeSuffix(ext)
            while ((base + ext).toByteArray(Charsets.UTF_8).size > 200) base = base.dropLast(1)
            if (base.isNotEmpty() && base.last().isHighSurrogate()) base = base.dropLast(1)
            return base + ext
        }

        fun getSafeDestinationFile(baseDir: File, filename: String): File {
            if (!baseDir.exists()) {
                baseDir.mkdirs()
            }
            val cleanName = sanitizeFilename(filename)
            var destination = File(baseDir, cleanName)

            // Strictly enforce directory containment
            val canonicalBase = baseDir.canonicalPath
            if (!destination.canonicalPath.startsWith(canonicalBase + File.separator)) {
                throw SecurityException("Path traversal attempt detected in filename: $filename")
            }

            var counter = 1
            val dotIndex = cleanName.lastIndexOf('.')
            val nameWithoutExt = if (dotIndex > 0) cleanName.substring(0, dotIndex) else cleanName
            val ext = if (dotIndex > 0) cleanName.substring(dotIndex) else ""

            while (destination.exists()) {
                val candidateName = "$nameWithoutExt ($counter)$ext"
                destination = File(baseDir, candidateName)
                if (!destination.canonicalPath.startsWith(canonicalBase + File.separator)) {
                    throw SecurityException("Path traversal attempt detected in renamed file")
                }
                counter++
            }
            return destination
        }
    }

    fun getFileName(uri: Uri): String {
        var name = "unnamed_file"
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex != -1) {
                        val str = cursor.getString(nameIndex)
                        if (!str.isNullOrBlank()) {
                            name = str
                        }
                    }
                }
            }
        } catch (e: Exception) {
            val lastSegment = uri.lastPathSegment
            if (!lastSegment.isNullOrBlank()) {
                name = lastSegment
            }
        }
        return sanitizeFilename(name)
    }

    fun getFileMetadata(uri: Uri): Pair<Long, String> {
        var size = 0L
        val mimeType = context.contentResolver.getType(uri) ?: "application/octet-stream"

        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIndex != -1) {
                        size = cursor.getLong(sizeIndex)
                    }
                }
            }
        } catch (e: Exception) {
            // Ignore
        }

        // Fallback size estimation from stream if content provider didn't return size
        if (size <= 0) {
            try {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    size = afd.length
                }
            } catch (e: Exception) {
                // Ignore
            }
        }

        return Pair(size, mimeType)
    }

    /** Reads through a file whose size isn't known, stopping once [limit] is passed. */
    fun countBytes(uri: Uri, limit: Long): Long {
        var total = 0L
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val buffer = ByteArray(256 * 1024)
            while (total <= limit) {
                val read = stream.read(buffer)
                if (read < 0) break
                total += read
            }
        }
        return total
    }

    fun computeSHA256(uri: Uri): String {
        val digest = MessageDigest.getInstance("SHA-256")
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val buffer = ByteArray(CHUNK_SIZE)
            var read: Int
            while (stream.read(buffer).also { read = it } != -1) {
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun computeSHA256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(CHUNK_SIZE)
            var read: Int
            while (stream.read(buffer).also { read = it } != -1) {
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
