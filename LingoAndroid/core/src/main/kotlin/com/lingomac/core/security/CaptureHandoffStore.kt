package com.lingomac.core.security

import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object CaptureHandoffStore {
    private val pending = ConcurrentHashMap<String, File>()

    fun isInsideDirectory(parentDir: File, candidate: File): Boolean = runCatching {
        val dirPath = parentDir.canonicalPath.trimEnd(File.separatorChar) + File.separatorChar
        val filePath = candidate.canonicalPath
        filePath.startsWith(dirPath)
    }.getOrDefault(false)

    fun isAllowedImageExtension(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg")
    }

    fun register(allowedDir: File, file: File): String {
        require(isInsideDirectory(allowedDir, file)) { "Capture file must reside inside allowed cache directory" }
        require(isAllowedImageExtension(file.name)) { "Capture file extension is not allowed" }
        val token = UUID.randomUUID().toString()
        pending[token] = file.canonicalFile
        return token
    }

    fun consume(allowedDir: File, token: String?): File? {
        if (token.isNullOrBlank()) return null
        val file = pending.remove(token) ?: return null
        if (!isInsideDirectory(allowedDir, file)) return null
        if (!isAllowedImageExtension(file.name)) return null
        if (!file.exists() || !file.isFile) return null
        return file
    }

    fun clear() {
        pending.clear()
    }
}
