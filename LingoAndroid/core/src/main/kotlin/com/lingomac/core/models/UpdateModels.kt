package com.lingomac.core.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

data class SemanticVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: String? = null
) : Comparable<SemanticVersion> {

    override fun toString(): String =
        if (preRelease.isNullOrEmpty()) "$major.$minor.$patch" else "$major.$minor.$patch-$preRelease"

    override fun compareTo(other: SemanticVersion): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)

        val lPre = preRelease
        val rPre = other.preRelease
        return when {
            lPre == null && rPre == null -> 0
            lPre == null -> 1
            rPre == null -> -1
            lPre == rPre -> 0
            else -> comparePreRelease(lPre, rPre)
        }
    }

    companion object {
        fun parse(raw: String): SemanticVersion? {
            var s = raw.trim()
            if (s.startsWith("v", ignoreCase = true)) {
                s = s.substring(1)
            }
            if (s.isEmpty()) return null

            val withoutBuild = s.substringBefore('+')
            val preParts = withoutBuild.split('-', limit = 2)
            val coreParts = preParts[0].split('.')
            if (coreParts.isEmpty() || coreParts.size > 3) return null

            val major = coreParts[0].toIntOrNull() ?: return null
            val minor = if (coreParts.size >= 2) coreParts[1].toIntOrNull() ?: return null else 0
            val patch = if (coreParts.size >= 3) coreParts[2].toIntOrNull() ?: return null else 0
            val pre = preParts.getOrNull(1)?.takeIf { it.isNotEmpty() }

            return SemanticVersion(major, minor, patch, pre)
        }

        fun parseAndroidTag(raw: String): SemanticVersion? {
            val trimmed = raw.trim()
            val stripped = if (trimmed.startsWith("android-", ignoreCase = true)) {
                trimmed.substring("android-".length)
            } else {
                trimmed
            }
            return parse(stripped)
        }

        private fun comparePreRelease(lhs: String, rhs: String): Int {
            val lParts = lhs.split('.')
            val rParts = rhs.split('.')
            val count = maxOf(lParts.size, rParts.size)
            for (i in 0 until count) {
                if (i >= lParts.size) return -1
                if (i >= rParts.size) return 1
                val l = lParts[i]
                val r = rParts[i]
                if (l == r) continue
                val li = l.toIntOrNull()
                val ri = r.toIntOrNull()
                return if (li != null && ri != null) {
                    li.compareTo(ri)
                } else {
                    l.compareTo(r)
                }
            }
            return 0
        }
    }
}

object AppVersion {
    const val CURRENT_STRING: String = "1.0.10"
    val current: SemanticVersion = SemanticVersion.parse(CURRENT_STRING) ?: SemanticVersion(1, 0, 10)
}

@Serializable
enum class UpdateCheckInterval(val displayName: String, val intervalMs: Long?) {
    @SerialName("manualOnly")
    MANUAL_ONLY("仅手动检查", null),

    @SerialName("daily")
    DAILY("每天", 86_400_000L),

    @SerialName("every3Days")
    EVERY_3_DAYS("每 3 天", 259_200_000L),

    @SerialName("weekly")
    WEEKLY("每周", 604_800_000L)
}

enum class UpdateSource(val displayName: String) {
    RELEASE("GitHub Release"),
    TAG("Git Tag")
}

data class ReleaseAsset(
    val name: String,
    val downloadURL: String,
    val sizeBytes: Long
)

data class UpdateReleaseInfo(
    val tagName: String,
    val version: SemanticVersion,
    val title: String,
    val releaseNotes: String,
    val htmlURL: String,
    val publishedAtIso: String? = null,
    val apkAsset: ReleaseAsset? = null,
    val source: UpdateSource
)

sealed class UpdateCheckOutcome {
    data class UpToDate(val latestVersion: SemanticVersion?) : UpdateCheckOutcome()
    data class UpdateAvailable(val info: UpdateReleaseInfo) : UpdateCheckOutcome()
}

sealed class UpdateException(message: String) : Exception(message) {
    class InvalidRepository(raw: String) : UpdateException("无效的 GitHub 仓库地址：$raw")
    class UntrustedDownloadURL(url: String) : UpdateException("已拦截非可信下载来源：$url")
    class HttpError(val statusCode: Int, detail: String) : UpdateException("检查更新失败 (HTTP $statusCode)：$detail")
    class RateLimited : UpdateException("GitHub API 请求达到速率限制，请稍后重试。")
    class NetworkError(detail: String) : UpdateException("更新网络请求异常：$detail")
    class FileWriteError(detail: String) : UpdateException("写入安装包失败：$detail")
}
