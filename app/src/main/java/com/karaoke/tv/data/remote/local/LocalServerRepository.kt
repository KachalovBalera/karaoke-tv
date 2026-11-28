package com.karaoke.tv.data.remote.local

import android.util.Log
import androidx.room.withTransaction
import com.google.gson.JsonParser
import com.karaoke.tv.data.local.KaraokeDatabase
import com.karaoke.tv.data.local.entity.KaraokeVersionEntity
import com.karaoke.tv.data.local.entity.SongEntity
import com.karaoke.tv.domain.engine.SongFilenameParser
import com.karaoke.tv.domain.model.PlaybackAvailability
import com.karaoke.tv.domain.model.SourceType
import com.karaoke.tv.domain.model.VerificationStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Client for communicating with the local Windows HTTP karaoke media server.
 * Completely isolated from Google Drive (stores versions strictly with SourceType.LOCAL_SERVER).
 */
class LocalServerRepository(
    private val database: KaraokeDatabase,
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
) {

    companion object {
        private const val TAG = "LocalServerRepo"
    }

    data class LocalSyncResult(
        val totalFiles: Int,
        val totalUniqueSongs: Int,
        val durationMs: Long
    )

    data class LocalMediaFile(
        val id: String,
        val filename: String,
        val streamUrl: String
    )

    suspend fun checkConnection(baseUrl: String): Boolean = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (cleanBase.isBlank()) return@withContext false

        val candidatePaths = listOf("/api/health", "/api/songs", "/songs", "/")
        for (path in candidatePaths) {
            val ok = runCatching {
                val req = Request.Builder().url("$cleanBase$path").build()
                okHttpClient.newCall(req).execute().use { it.isSuccessful }
            }.getOrDefault(false)
            if (ok) return@withContext true
        }
        false
    }

    suspend fun syncCatalog(baseUrl: String): LocalSyncResult = withContext(Dispatchers.IO) {
        val startTime = System.currentTimeMillis()
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (cleanBase.isBlank()) {
            throw IOException("Адрес локального сервера не указан")
        }

        val responseJson = fetchCatalogJson(cleanBase)
        val parsedFiles = parseLocalFilesJson(cleanBase, responseJson)

        val grouped = LinkedHashMap<String, MutableList<LocalMediaFile>>()
        for (file in parsedFiles.distinctBy { it.id }) {
            val parsed = SongFilenameParser.parse(file.filename)
            grouped.getOrPut(parsed.normalizedKey) { mutableListOf() }.add(file)
        }

        val existingById = database.songDao().getAllSongs().associateBy { it.id }
        val songsToInsert = ArrayList<SongEntity>(grouped.size)
        val versionsToInsert = ArrayList<KaraokeVersionEntity>(parsedFiles.size)
        val now = System.currentTimeMillis()

        for ((normalizedKey, files) in grouped) {
            val songId = generateLocalSongId(normalizedKey)
            val versions = files.map { f ->
                val info = SongFilenameParser.parse(f.filename)
                KaraokeVersionEntity(
                    id = "local_ver_${f.id}",
                    songId = songId,
                    source = SourceType.LOCAL_SERVER,
                    sourceVideoId = f.id,
                    title = info.title,
                    channelOrAuthor = info.artist,
                    thumbnailUrl = "",
                    durationSeconds = 0,
                    videoUrl = f.streamUrl,
                    embedUrl = f.streamUrl,
                    quality = info.quality,
                    karaokeScore = 0.95f,
                    userRatingAverage = 5.0f,
                    ratingCount = 1,
                    isEmbeddable = true,
                    verificationStatus = VerificationStatus.VERIFIED_KARAOKE,
                    availabilityStatus = PlaybackAvailability.AVAILABLE,
                    lastCheckedTs = now
                )
            }
            val bestVersion = versions.first()
            val primaryInfo = SongFilenameParser.parse(files.first().filename)
            val existing = existingById[songId]
            val keywords = "${SongFilenameParser.normalizeText(primaryInfo.artist)} ${SongFilenameParser.normalizeText(primaryInfo.title)}"

            songsToInsert.add(
                SongEntity(
                    id = songId,
                    title = bestVersion.title,
                    artist = bestVersion.channelOrAuthor,
                    coverUrl = "",
                    category = "Локальный сервер",
                    timesSung = existing?.timesSung ?: 0,
                    bestVersionId = bestVersion.id,
                    normalizedKey = normalizedKey,
                    searchKeywords = keywords,
                    createdAt = existing?.createdAt ?: now
                )
            )
            versionsToInsert.addAll(versions)
        }

        database.withTransaction {
            val chunkSize = 400
            for (i in 0 until songsToInsert.size step chunkSize) {
                database.songDao().insertSongs(songsToInsert.subList(i, minOf(i + chunkSize, songsToInsert.size)))
            }
            for (i in 0 until versionsToInsert.size step chunkSize) {
                database.karaokeVersionDao().insertVersions(versionsToInsert.subList(i, minOf(i + chunkSize, versionsToInsert.size)))
            }

            // Remove only stale LOCAL_SERVER versions; GOOGLE_DRIVE entries are never touched
            val newIds = versionsToInsert.map { it.id }.toHashSet()
            val existingLocalIds = database.karaokeVersionDao().getVersionIdsBySource(SourceType.LOCAL_SERVER)
            val staleIds = existingLocalIds.filter { it !in newIds }
            for (i in 0 until staleIds.size step chunkSize) {
                database.karaokeVersionDao().deleteVersionsByIds(staleIds.subList(i, minOf(i + chunkSize, staleIds.size)))
            }
        }

        Log.i(TAG, "Local server sync finished: ${songsToInsert.size} songs, ${versionsToInsert.size} files")
        LocalSyncResult(
            totalFiles = parsedFiles.size,
            totalUniqueSongs = songsToInsert.size,
            durationMs = System.currentTimeMillis() - startTime
        )
    }

    private fun fetchCatalogJson(cleanBase: String): String {
        val endpoints = listOf("/api/songs", "/songs", "/api/files")
        var lastError: Exception? = null
        for (ep in endpoints) {
            try {
                val request = Request.Builder().url("$cleanBase$ep").build()
                okHttpClient.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string().orEmpty()
                        if (body.isNotBlank()) return body
                    }
                }
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw IOException("Локальный сервер недоступен по адресу $cleanBase", lastError)
    }

    internal fun parseLocalFilesJson(cleanBase: String, jsonStr: String): List<LocalMediaFile> {
        val root = JsonParser.parseString(jsonStr)
        val array = when {
            root.isJsonArray -> root.asJsonArray
            root.isJsonObject && root.asJsonObject.has("files") -> root.asJsonObject.getAsJsonArray("files")
            root.isJsonObject && root.asJsonObject.has("songs") -> root.asJsonObject.getAsJsonArray("songs")
            else -> return emptyList()
        }

        val result = mutableListOf<LocalMediaFile>()
        for (elem in array) {
            if (elem.isJsonPrimitive) {
                val name = elem.asString
                val id = md5Hex(name)
                val url = "$cleanBase/media/${URLEncoder.encode(name, "UTF-8").replace("+", "%20")}"
                result.add(LocalMediaFile(id = id, filename = name, streamUrl = url))
            } else if (elem.isJsonObject) {
                val obj = elem.asJsonObject
                val name = obj.get("filename")?.asString
                    ?: obj.get("name")?.asString
                    ?: obj.get("title")?.asString
                    ?: continue
                val id = obj.get("id")?.asString ?: md5Hex(name)
                val rawUrl = obj.get("url")?.asString ?: obj.get("streamUrl")?.asString
                val streamUrl = when {
                    rawUrl.isNullOrBlank() -> "$cleanBase/media/${URLEncoder.encode(name, "UTF-8").replace("+", "%20")}"
                    rawUrl.startsWith("http") -> rawUrl
                    rawUrl.startsWith("/") -> "$cleanBase$rawUrl"
                    else -> "$cleanBase/$rawUrl"
                }
                result.add(LocalMediaFile(id = id, filename = name, streamUrl = streamUrl))
            }
        }
        return result
    }

    private fun generateLocalSongId(normalizedKey: String): String = "local_song_${md5Hex(normalizedKey)}"

    private fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
