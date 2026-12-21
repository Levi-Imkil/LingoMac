package com.lingomac.core.update

import com.lingomac.core.llm.NetworkRoutingHelper
import com.lingomac.core.llm.extractAPIErrorMessage
import com.lingomac.core.models.AppVersion
import com.lingomac.core.models.ReleaseAsset
import com.lingomac.core.models.SemanticVersion
import com.lingomac.core.models.UpdateCheckInterval
import com.lingomac.core.models.UpdateCheckOutcome
import com.lingomac.core.models.UpdateException
import com.lingomac.core.models.UpdateReleaseInfo
import com.lingomac.core.models.UpdateSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

class GitHubUpdateService(
    private val client: OkHttpClient = NetworkRoutingHelper.sharedClient
) {
    suspend fun checkLatestVersion(
        repository: String,
        currentVersion: SemanticVersion = AppVersion.current
    ): UpdateCheckOutcome = withContext(Dispatchers.IO) {
        val repo = normalizedRepository(repository)

        val (releaseCode, releaseBody, rateLimited) = fetchJSON("https://api.github.com/repos/$repo/releases?per_page=20")
        when {
            releaseCode == 200 -> {
                parseLatestAndroidReleaseJSON(releaseBody, repo)?.let { info ->
                    return@withContext if (info.version > currentVersion) {
                        UpdateCheckOutcome.UpdateAvailable(info)
                    } else {
                        UpdateCheckOutcome.UpToDate(info.version)
                    }
                }
            }
            releaseCode != 404 -> throwForHttpError(releaseCode, releaseBody, rateLimited)
        }

        val (tagsCode, tagsBody, tagsRateLimited) = fetchJSON("https://api.github.com/repos/$repo/tags?per_page=30")
        when (tagsCode) {
            200 -> {
                parseHighestAndroidTagJSON(tagsBody, repo)?.let { info ->
                    return@withContext if (info.version > currentVersion) {
                        UpdateCheckOutcome.UpdateAvailable(info)
                    } else {
                        UpdateCheckOutcome.UpToDate(info.version)
                    }
                }
                UpdateCheckOutcome.UpToDate(null)
            }
            404 -> UpdateCheckOutcome.UpToDate(null)
            else -> throwForHttpError(tagsCode, tagsBody, tagsRateLimited)
        }
    }

    suspend fun downloadAPK(
        asset: ReleaseAsset,
        destinationDirectory: File,
        onProgress: (progress: Double, downloadedBytes: Long, totalBytes: Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        if (!isTrustedGitHubURL(asset.downloadURL)) {
            throw UpdateException.UntrustedDownloadURL(asset.downloadURL)
        }
        if (!destinationDirectory.exists()) {
            destinationDirectory.mkdirs()
        }

        val request = Request.Builder()
            .url(asset.downloadURL)
            .header("User-Agent", "LingoAndroid/${AppVersion.CURRENT_STRING}")
            .build()

        val safeName = sanitizedFilename(asset.name)
        val finalFile = File(destinationDirectory, safeName)
        val partFile = File(destinationDirectory, ".$safeName.${System.nanoTime()}.part")

        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw UpdateException.HttpError(response.code, "下载安装包失败")
                }
                val finalURL = response.request.url.toString()
                if (!isTrustedGitHubURL(finalURL)) {
                    throw UpdateException.UntrustedDownloadURL(finalURL)
                }
                val body = response.body ?: throw UpdateException.FileWriteError("响应体为空")
                val expectedTotal = maxOf(body.contentLength(), asset.sizeBytes)
                var downloaded = 0L
                var lastReport = 0L
                val buffer = ByteArray(65_536)

                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (downloaded - lastReport >= 65_536L) {
                                lastReport = downloaded
                                val progress = if (expectedTotal > 0) (downloaded.toDouble() / expectedTotal).coerceIn(0.0, 1.0) else 0.0
                                onProgress(progress, downloaded, expectedTotal)
                            }
                        }
                    }
                }

                if (finalFile.exists()) finalFile.delete()
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
                onProgress(1.0, downloaded, maxOf(expectedTotal, downloaded))
                finalFile
            }
        } catch (e: UpdateException) {
            partFile.delete()
            throw e
        } catch (e: IOException) {
            partFile.delete()
            throw UpdateException.NetworkError(e.message ?: "下载连接中断")
        }
    }

    private fun fetchJSON(url: String): Triple<Int, String, Boolean> {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "LingoAndroid/${AppVersion.CURRENT_STRING}")
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                val rateLimited = response.code == 403 && response.header("X-RateLimit-Remaining") == "0"
                Triple(response.code, response.body?.string().orEmpty(), rateLimited)
            }
        } catch (e: IOException) {
            throw UpdateException.NetworkError(e.message ?: "IO 异常")
        }
    }

    private fun throwForHttpError(code: Int, body: String, rateLimited: Boolean): Nothing {
        if (rateLimited) throw UpdateException.RateLimited()
        throw UpdateException.HttpError(code, extractAPIErrorMessage(body))
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun shouldAutoCheck(
            autoEnabled: Boolean,
            interval: UpdateCheckInterval,
            lastCheckedAtEpochMs: Long?,
            nowEpochMs: Long = System.currentTimeMillis()
        ): Boolean {
            if (!autoEnabled) return false
            val span = interval.intervalMs ?: return false
            if (lastCheckedAtEpochMs == null) return true
            return (nowEpochMs - lastCheckedAtEpochMs) >= span
        }

        fun normalizedRepository(raw: String): String {
            val cleaned = raw.trim()
                .removePrefix("https://github.com/")
                .removePrefix("http://github.com/")
                .removePrefix("git@github.com:")
                .trim('/')
                .removeSuffix(".git")
            val parts = cleaned.split('/')
            val valid = parts.size == 2 &&
                parts.all { part -> part.isNotEmpty() && part.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' } }
            if (!valid) throw UpdateException.InvalidRepository(raw)
            return "${parts[0]}/${parts[1]}"
        }

        fun isTrustedGitHubURL(rawUrl: String): Boolean {
            val url = rawUrl.toHttpUrlOrNull() ?: return false
            if (!url.scheme.equals("https", ignoreCase = true)) return false
            val host = url.host.lowercase()
            return host == "github.com" ||
                host == "api.github.com" ||
                host == "codeload.github.com" ||
                host.endsWith(".githubusercontent.com")
        }

        fun parseReleaseJSON(raw: String, repository: String): UpdateReleaseInfo? {
            val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
            return parseReleaseObject(root, repository) { SemanticVersion.parse(it) }
        }

        fun parseLatestAndroidReleaseJSON(raw: String, repository: String): UpdateReleaseInfo? {
            val list = runCatching { json.parseToJsonElement(raw) as? JsonArray }.getOrNull() ?: return null
            var best: UpdateReleaseInfo? = null
            var bestIsAndroidTag = false

            for (entry in list) {
                val obj = entry as? JsonObject ?: continue
                if (obj["draft"]?.jsonPrimitive?.booleanOrNull == true) continue
                if (obj["prerelease"]?.jsonPrimitive?.booleanOrNull == true) continue
                val tagName = obj["tag_name"]?.jsonPrimitive?.contentOrNull ?: continue
                val isAndroidTag = tagName.startsWith("android-", ignoreCase = true)
                val info = parseReleaseObject(obj, repository) { SemanticVersion.parseAndroidTag(it) } ?: continue
                if (!isAndroidTag && info.apkAsset == null) continue

                val currentBest = best
                if (currentBest == null ||
                    info.version > currentBest.version ||
                    (info.version == currentBest.version && isAndroidTag && !bestIsAndroidTag)
                ) {
                    best = info
                    bestIsAndroidTag = isAndroidTag
                }
            }
            return best
        }

        private fun parseReleaseObject(
            root: JsonObject,
            repository: String,
            versionParser: (String) -> SemanticVersion?
        ): UpdateReleaseInfo? {
            val tagName = root["tag_name"]?.jsonPrimitive?.contentOrNull ?: return null
            val version = versionParser(tagName) ?: return null

            val htmlStr = root["html_url"]?.jsonPrimitive?.contentOrNull
                ?: "https://github.com/$repository/releases/tag/$tagName"
            if (!isTrustedGitHubURL(htmlStr)) return null

            val title = root["name"]?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() } ?: "Lingo $tagName"
            val body = root["body"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val publishedAt = root["published_at"]?.jsonPrimitive?.contentOrNull

            val apkAssets = mutableListOf<ReleaseAsset>()
            (root["assets"] as? JsonArray)?.forEach { entry ->
                val obj = entry as? JsonObject ?: return@forEach
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                if (!name.endsWith(".apk", ignoreCase = true)) return@forEach
                val urlStr = obj["browser_download_url"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                if (!isTrustedGitHubURL(urlStr)) return@forEach
                val size = obj["size"]?.jsonPrimitive?.longOrNull ?: 0L
                apkAssets.add(ReleaseAsset(name = name, downloadURL = urlStr, sizeBytes = size))
            }

            val preferredAPK = apkAssets.firstOrNull {
                val lower = it.name.lowercase()
                lower.contains("arm64") || lower.contains("universal")
            } ?: apkAssets.firstOrNull()

            return UpdateReleaseInfo(
                tagName = tagName,
                version = version,
                title = title,
                releaseNotes = body.ifEmpty { "暂无详细更新日志，可前往 GitHub Release 页面查看。" },
                htmlURL = htmlStr,
                publishedAtIso = publishedAt,
                apkAsset = preferredAPK,
                source = UpdateSource.RELEASE
            )
        }

        fun parseHighestAndroidTagJSON(raw: String, repository: String): UpdateReleaseInfo? {
            val list = runCatching { json.parseToJsonElement(raw) as? JsonArray }.getOrNull() ?: return null
            var bestTag: String? = null
            var bestVer: SemanticVersion? = null

            for (entry in list) {
                val obj = entry as? JsonObject ?: continue
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: continue
                if (!name.startsWith("android-", ignoreCase = true)) continue
                val ver = SemanticVersion.parseAndroidTag(name) ?: continue
                if (bestVer == null || ver > bestVer) {
                    bestTag = name
                    bestVer = ver
                }
            }

            val winnerTag = bestTag ?: return null
            val winnerVer = bestVer ?: return null
            val htmlStr = "https://github.com/$repository/releases/tag/$winnerTag"
            if (!isTrustedGitHubURL(htmlStr)) return null

            return UpdateReleaseInfo(
                tagName = winnerTag,
                version = winnerVer,
                title = "LingoAndroid $winnerTag",
                releaseNotes = "检测到新的 Android Git Tag（$winnerTag）。该版本暂未上传预编译 APK 附件，请前往 GitHub 页面查看。",
                htmlURL = htmlStr,
                publishedAtIso = null,
                apkAsset = null,
                source = UpdateSource.TAG
            )
        }

        fun parseHighestTagJSON(raw: String, repository: String): UpdateReleaseInfo? {
            val list = runCatching { json.parseToJsonElement(raw) as? JsonArray }.getOrNull() ?: return null
            var bestTag: String? = null
            var bestVer: SemanticVersion? = null

            for (entry in list) {
                val obj = entry as? JsonObject ?: continue
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: continue
                val ver = SemanticVersion.parse(name) ?: continue
                if (bestVer == null || ver > bestVer) {
                    bestTag = name
                    bestVer = ver
                }
            }

            val winnerTag = bestTag ?: return null
            val winnerVer = bestVer ?: return null
            val htmlStr = "https://github.com/$repository/releases/tag/$winnerTag"
            if (!isTrustedGitHubURL(htmlStr)) return null

            return UpdateReleaseInfo(
                tagName = winnerTag,
                version = winnerVer,
                title = "Lingo $winnerTag",
                releaseNotes = "检测到新的 Git Tag（$winnerTag）。该版本暂未上传预编译 APK 附件，请前往 GitHub 页面查看。",
                htmlURL = htmlStr,
                publishedAtIso = null,
                apkAsset = null,
                source = UpdateSource.TAG
            )
        }

        private fun sanitizedFilename(name: String): String {
            val base = name.substringAfterLast('/').substringAfterLast('\\')
            val cleaned = base.map { ch ->
                if (ch.isLetterOrDigit() || ch == '.' || ch == '-' || ch == '_') ch else '_'
            }.joinToString("")
            if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") {
                return "Lingo-Update.apk"
            }
            return if (cleaned.endsWith(".apk", ignoreCase = true)) cleaned else "$cleaned.apk"
        }
    }
}
