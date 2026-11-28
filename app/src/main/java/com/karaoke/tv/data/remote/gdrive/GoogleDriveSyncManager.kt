package com.karaoke.tv.data.remote.gdrive

import android.util.Log
import androidx.room.withTransaction
import com.karaoke.tv.data.local.KaraokeDatabase
import com.karaoke.tv.data.local.entity.KaraokeVersionEntity
import com.karaoke.tv.data.local.entity.SongEntity
import com.karaoke.tv.domain.engine.SongFilenameParser
import com.karaoke.tv.domain.model.PlaybackAvailability
import com.karaoke.tv.domain.model.SourceType
import com.karaoke.tv.domain.model.VerificationStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/**
 * Manages scanning, parsing, deduplication, and persistent synchronization of Google Drive songs
 * into the local Room database.
 */
class GoogleDriveSyncManager(
    private val database: KaraokeDatabase,
    private val repository: GoogleDriveRepository
) {

    companion object {
        private const val TAG = "GDriveSyncManager"

        internal fun generateDeterministicSongId(normalizedKey: String): String {
            val digest = MessageDigest.getInstance("MD5").digest(normalizedKey.toByteArray(Charsets.UTF_8))
            val hex = digest.joinToString("") { "%02x".format(it) }
            return "gdrive_song_$hex"
        }

        internal fun versionQualityWeight(quality: String): Int {
            val q = quality.lowercase()
            return when {
                q.contains("4k") || q.contains("2160") || q.contains("uhd") -> 400
                q.contains("1080") || q.contains("fhd") -> 300
                q.contains("720") || q.contains("hd") -> 200
                else -> 100
            }
        }

        /**
         * Builds an idempotent sync plan from raw Drive files and existing Room songs.
         */
        internal fun buildSyncPlan(
            rawFiles: List<GoogleDriveRepository.DriveFileItem>,
            existingSongs: List<SongEntity>,
            mediaUrlProvider: (String) -> String = { fileId ->
                "https://www.googleapis.com/drive/v3/files/$fileId?alt=media"
            },
            nowMs: Long = System.currentTimeMillis()
        ): SyncPlan {
            val uniqueFiles = rawFiles.distinctBy { it.id }

            val fileGroupByNormalizedKey = LinkedHashMap<String, MutableList<GoogleDriveRepository.DriveFileItem>>()
            val parsedInfoCache = HashMap<String, com.karaoke.tv.domain.engine.ParsedSongInfo>(uniqueFiles.size)

            for (file in uniqueFiles) {
                val parsed = SongFilenameParser.parse(file.name)
                parsedInfoCache[file.id] = parsed
                fileGroupByNormalizedKey.getOrPut(parsed.normalizedKey) { mutableListOf() }.add(file)
            }

            val totalUniqueSongs = fileGroupByNormalizedKey.size
            val duplicateMergedCount = uniqueFiles.size - totalUniqueSongs

            val existingById = existingSongs.associateBy { it.id }
            val existingByNormalizedKey = HashMap<String, MutableList<SongEntity>>()
            for (existing in existingSongs) {
                val key = existing.normalizedKey.ifBlank {
                    SongFilenameParser.buildNormalizedKey(existing.artist, existing.title)
                }
                existingByNormalizedKey.getOrPut(key) { mutableListOf() }.add(existing)
            }

            val songsToInsert = ArrayList<SongEntity>(totalUniqueSongs)
            val versionsToInsert = ArrayList<KaraokeVersionEntity>(uniqueFiles.size)
            val migrations = mutableListOf<SongIdMigration>()

            for ((normalizedKey, files) in fileGroupByNormalizedKey) {
                val songId = generateDeterministicSongId(normalizedKey)

                val versionsForThisSong = files.map { file ->
                    val parsed = parsedInfoCache[file.id] ?: SongFilenameParser.parse(file.name)
                    val versionId = "gdrive_ver_${file.id}"
                    val mediaUrl = mediaUrlProvider(file.id)

                    KaraokeVersionEntity(
                        id = versionId,
                        songId = songId,
                        source = SourceType.GOOGLE_DRIVE,
                        sourceVideoId = file.id,
                        title = parsed.title,
                        channelOrAuthor = parsed.artist,
                        thumbnailUrl = file.thumbnailLink.orEmpty(),
                        durationSeconds = 0,
                        videoUrl = mediaUrl,
                        embedUrl = mediaUrl,
                        quality = parsed.quality,
                        karaokeScore = 0.95f,
                        userRatingAverage = 5.0f,
                        ratingCount = 1,
                        isEmbeddable = true,
                        verificationStatus = VerificationStatus.VERIFIED_KARAOKE,
                        availabilityStatus = PlaybackAvailability.AVAILABLE,
                        lastCheckedTs = nowMs
                    )
                }

                val bestVersion = versionsForThisSong.maxByOrNull { versionQualityWeight(it.quality) }
                    ?: versionsForThisSong.first()

                val matchingExistingList = existingByNormalizedKey[normalizedKey].orEmpty()
                val directExisting = existingById[songId]
                val preservedTimesSung = maxOf(
                    directExisting?.timesSung ?: 0,
                    matchingExistingList.maxOfOrNull { it.timesSung } ?: 0
                )
                val preservedCreatedAt = directExisting?.createdAt
                    ?: matchingExistingList.minOfOrNull { it.createdAt }
                    ?: nowMs

                for (legacy in matchingExistingList) {
                    if (legacy.id != songId) {
                        migrations.add(
                            SongIdMigration(
                                oldSongId = legacy.id,
                                newSongId = songId,
                                newBestVersionId = bestVersion.id
                            )
                        )
                    }
                }

                val parsedPrimary = parsedInfoCache[files.first().id]
                    ?: SongFilenameParser.parse(files.first().name)

                val searchKeywords = buildString {
                    append(SongFilenameParser.normalizeText(parsedPrimary.artist))
                    append(" ")
                    append(SongFilenameParser.normalizeText(parsedPrimary.title))
                }

                val songEntity = SongEntity(
                    id = songId,
                    title = bestVersion.title,
                    artist = bestVersion.channelOrAuthor,
                    coverUrl = bestVersion.thumbnailUrl,
                    category = "Google Drive",
                    timesSung = preservedTimesSung,
                    bestVersionId = bestVersion.id,
                    normalizedKey = normalizedKey,
                    searchKeywords = searchKeywords,
                    createdAt = preservedCreatedAt
                )

                songsToInsert.add(songEntity)
                versionsToInsert.addAll(versionsForThisSong)
            }

            return SyncPlan(
                uniqueInputFilesCount = uniqueFiles.size,
                songsToInsert = songsToInsert,
                versionsToInsert = versionsToInsert,
                migrations = migrations,
                duplicateVersionsMerged = duplicateMergedCount
            )
        }
    }

    data class SyncProgress(
        val currentPage: Int,
        val totalScannedFiles: Int,
        val statusMessage: String
    )

    data class SyncResult(
        val totalDriveFiles: Int,
        val totalUniqueSongs: Int,
        val totalVersions: Int,
        val duplicateVersionsMerged: Int,
        val removedStaleVersions: Int = 0,
        val migratedSongsCount: Int = 0,
        val durationMs: Long
    )

    internal data class SongIdMigration(
        val oldSongId: String,
        val newSongId: String,
        val newBestVersionId: String
    )

    internal data class SyncPlan(
        val uniqueInputFilesCount: Int,
        val songsToInsert: List<SongEntity>,
        val versionsToInsert: List<KaraokeVersionEntity>,
        val migrations: List<SongIdMigration>,
        val duplicateVersionsMerged: Int
    )

    /**
     * Synchronizes all video files from a Google Drive folder into Room.
     * Fully idempotent: re-syncing updates records without duplicates, removes stale deleted versions,
     * and preserves user favorites, history, queue items, and timesSung statistics.
     */
    suspend fun syncFolder(
        folderId: String,
        onProgress: ((SyncProgress) -> Unit)? = null
    ): SyncResult = withContext(Dispatchers.IO) {
        val startTime = System.currentTimeMillis()
        Log.i(TAG, "Starting sync for folder: $folderId")

        // 1. Fetch all files via pagination
        val allFiles = mutableListOf<GoogleDriveRepository.DriveFileItem>()
        var pageToken: String? = null
        var pageNum = 0

        do {
            pageNum++
            onProgress?.invoke(
                SyncProgress(
                    currentPage = pageNum,
                    totalScannedFiles = allFiles.size,
                    statusMessage = "Загрузка страницы #$pageNum..."
                )
            )

            val page = repository.listFiles(
                folderId = folderId,
                pageSize = 1000,
                pageToken = pageToken,
                onlyVideos = true
            )

            allFiles.addAll(page.files)
            Log.d(TAG, "Page #$pageNum fetched: ${page.files.size} items (total: ${allFiles.size})")
            pageToken = page.nextPageToken
        } while (!pageToken.isNullOrBlank())

        syncFromFileList(allFiles, startTime)
    }

    /**
     * Persists a list of Drive files idempotently inside a single Room transaction.
     */
    internal suspend fun syncFromFileList(
        rawFiles: List<GoogleDriveRepository.DriveFileItem>,
        startTimeMs: Long = System.currentTimeMillis()
    ): SyncResult = withContext(Dispatchers.IO) {
        val existingSongs = database.songDao().getAllSongs()
        val plan = buildSyncPlan(
            rawFiles = rawFiles,
            existingSongs = existingSongs,
            mediaUrlProvider = { repository.getMediaStreamUrl(it) }
        )
        Log.i(
            TAG,
            "Sync plan built: ${plan.uniqueInputFilesCount} unique Drive files -> " +
                "${plan.songsToInsert.size} unique songs (${plan.duplicateVersionsMerged} merged, ${plan.migrations.size} migrations)"
        )

        var removedStaleCount = 0

        database.withTransaction {
            val chunkSize = 400
            for (i in 0 until plan.songsToInsert.size step chunkSize) {
                val chunk = plan.songsToInsert.subList(i, minOf(i + chunkSize, plan.songsToInsert.size))
                database.songDao().insertSongs(chunk)
            }

            for (i in 0 until plan.versionsToInsert.size step chunkSize) {
                val chunk = plan.versionsToInsert.subList(i, minOf(i + chunkSize, plan.versionsToInsert.size))
                database.karaokeVersionDao().insertVersions(chunk)
            }

            // Migrate user favorites, history, and queue references from legacy/old Drive songIds
            for (migration in plan.migrations) {
                database.favoriteDao().migrateFavoriteSongId(migration.oldSongId, migration.newSongId)
                database.historyDao().migrateHistorySongId(
                    migration.oldSongId,
                    migration.newSongId,
                    migration.newBestVersionId
                )
                database.queueDao().migrateQueueSongId(
                    migration.oldSongId,
                    migration.newSongId,
                    migration.newBestVersionId
                )
            }

            // Refresh queue and history selectedVersionId for canonical songs whose Google Drive File ID changed
            for (song in plan.songsToInsert) {
                val newBestVerId = song.bestVersionId
                if (!newBestVerId.isNullOrBlank()) {
                    database.queueDao().updateVersionForSong(song.id, newBestVerId)
                    database.historyDao().updateDriveVersionForSong(song.id, newBestVerId)
                }
            }

            // Remove stale GOOGLE_DRIVE versions no longer present in the target folder (never touches LOCAL_SERVER)
            val newVersionIds = plan.versionsToInsert.map { it.id }.toHashSet()
            val existingDriveVersionIds = database.karaokeVersionDao().getVersionIdsBySource(SourceType.GOOGLE_DRIVE)
            val staleVersionIds = existingDriveVersionIds.filter { it !in newVersionIds }
            removedStaleCount = staleVersionIds.size

            for (i in 0 until staleVersionIds.size step chunkSize) {
                val chunk = staleVersionIds.subList(i, minOf(i + chunkSize, staleVersionIds.size))
                database.karaokeVersionDao().deleteVersionsByIds(chunk)
            }

            // Clean up orphaned song rows that have no versions AND are not referenced by favorites/history
            val orphanedSongIds = database.songDao().getOrphanedSongIds()
            for (i in 0 until orphanedSongIds.size step chunkSize) {
                val chunk = orphanedSongIds.subList(i, minOf(i + chunkSize, orphanedSongIds.size))
                database.songDao().deleteSongsByIds(chunk)
            }
        }

        val duration = System.currentTimeMillis() - startTimeMs
        Log.i(
            TAG,
            "Sync complete in ${duration}ms: ${plan.songsToInsert.size} songs, " +
                "${plan.versionsToInsert.size} versions, $removedStaleCount stale versions removed"
        )

        SyncResult(
            totalDriveFiles = plan.uniqueInputFilesCount,
            totalUniqueSongs = plan.songsToInsert.size,
            totalVersions = plan.versionsToInsert.size,
            duplicateVersionsMerged = plan.duplicateVersionsMerged,
            removedStaleVersions = removedStaleCount,
            migratedSongsCount = plan.migrations.size,
            durationMs = duration
        )
    }

}
