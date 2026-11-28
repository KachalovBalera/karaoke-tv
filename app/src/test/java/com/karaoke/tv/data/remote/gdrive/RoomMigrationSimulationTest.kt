package com.karaoke.tv.data.remote.gdrive

import com.karaoke.tv.data.local.entity.FavoriteEntity
import com.karaoke.tv.data.local.entity.KaraokeVersionEntity
import com.karaoke.tv.data.local.entity.PlaybackHistoryEntity
import com.karaoke.tv.data.local.entity.QueueItemEntity
import com.karaoke.tv.data.local.entity.SongEntity
import com.karaoke.tv.domain.model.PlaybackAvailability
import com.karaoke.tv.domain.model.QueueStatus
import com.karaoke.tv.domain.model.SourceType
import com.karaoke.tv.domain.model.VerificationStatus
import com.karaoke.tv.presentation.KaraokeViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Simulates first-launch migration on a copy of existing Room tables from v1.3.1 (old Drive + legacy IDs + duplicates + LOCAL_SERVER)
 * to v1.4.0 (new Google Drive Folder ID & new File IDs), verifying zero user data loss, no duplicate buildup, and strict source isolation.
 */
class RoomMigrationSimulationTest {

    private class SimulatedRoomTables {
        val songs = linkedMapOf<String, SongEntity>()
        val versions = linkedMapOf<String, KaraokeVersionEntity>()
        val favorites = linkedSetOf<String>()
        val history = mutableListOf<PlaybackHistoryEntity>()
        val queue = mutableListOf<QueueItemEntity>()
    }

    private fun applyDriveSyncTransaction(
        tables: SimulatedRoomTables,
        newFiles: List<GoogleDriveRepository.DriveFileItem>
    ): GoogleDriveSyncManager.SyncPlan {
        val plan = GoogleDriveSyncManager.buildSyncPlan(newFiles, tables.songs.values.toList(), nowMs = 5000L)

        // 1. Upsert songs and versions
        plan.songsToInsert.forEach { tables.songs[it.id] = it }
        plan.versionsToInsert.forEach { tables.versions[it.id] = it }

        // 2. Migrate favorites, history, and queue for legacy/renamed songIds
        for (m in plan.migrations) {
            if (tables.favorites.remove(m.oldSongId)) {
                tables.favorites.add(m.newSongId)
            }
            for (i in tables.history.indices) {
                val h = tables.history[i]
                if (h.songId == m.oldSongId) {
                    tables.history[i] = h.copy(songId = m.newSongId, versionId = m.newBestVersionId)
                }
            }
            for (i in tables.queue.indices) {
                val q = tables.queue[i]
                if (q.songId == m.oldSongId) {
                    tables.queue[i] = q.copy(songId = m.newSongId, selectedVersionId = m.newBestVersionId)
                }
            }
        }

        // 3. Rebind canonical song references to new Google Drive File IDs (preserving LOCAL_SERVER queue items)
        for (song in plan.songsToInsert) {
            val newBestVerId = song.bestVersionId ?: continue
            for (i in tables.queue.indices) {
                val q = tables.queue[i]
                if (q.songId == song.id && !q.selectedVersionId.startsWith("local_ver_")) {
                    tables.queue[i] = q.copy(selectedVersionId = newBestVerId)
                }
            }
            for (i in tables.history.indices) {
                val h = tables.history[i]
                if (h.songId == song.id && h.source == SourceType.GOOGLE_DRIVE) {
                    tables.history[i] = h.copy(versionId = newBestVerId)
                }
            }
        }

        // 4. Remove stale GOOGLE_DRIVE versions only (never touch LOCAL_SERVER)
        val newVersionIds = plan.versionsToInsert.map { it.id }.toSet()
        val staleDriveIds = tables.versions.values
            .filter { it.source == SourceType.GOOGLE_DRIVE && it.id !in newVersionIds }
            .map { it.id }
        staleDriveIds.forEach { tables.versions.remove(it) }

        // 5. Remove orphaned songs without versions AND not referenced by favorites/history
        val referencedIds = tables.versions.values.map { it.songId }.toSet() +
            tables.favorites +
            tables.history.map { it.songId }
        val orphanedIds = tables.songs.keys.filter { it !in referencedIds }
        orphanedIds.forEach { tables.songs.remove(it) }

        return plan
    }

    @Test
    fun legacyFolderIdsAutoMigrateToActiveNewDriveFolder() {
        assertEquals(
            KaraokeViewModel.DEFAULT_GOOGLE_DRIVE_FOLDER_ID,
            KaraokeViewModel.resolveEffectiveFolderId(null)
        )
        assertEquals(
            KaraokeViewModel.DEFAULT_GOOGLE_DRIVE_FOLDER_ID,
            KaraokeViewModel.resolveEffectiveFolderId("1c4A8nQFB4lF-QayBn8bELY1X__twQLXC")
        )
        assertEquals(
            KaraokeViewModel.DEFAULT_GOOGLE_DRIVE_FOLDER_ID,
            KaraokeViewModel.resolveEffectiveFolderId("1he2TGzuf0AYD4567ZG24hVwiguQv7a92")
        )
        assertEquals(
            "custom_user_folder_id_123",
            KaraokeViewModel.resolveEffectiveFolderId("custom_user_folder_id_123")
        )
    }

    @Test
    fun firstLaunchAfterUpdateTriggersAutoMigrationEvenWhenOldDbHasSongs() {
        val activeId = KaraokeViewModel.DEFAULT_GOOGLE_DRIVE_FOLDER_ID
        assertTrue(
            KaraokeViewModel.shouldTriggerAutoMigration(
                activeSource = SourceType.GOOGLE_DRIVE,
                hasCredentials = true,
                activeFolderId = activeId,
                syncedFolderId = "",
                driveSongsCount = 8050
            )
        )
        assertFalse(
            KaraokeViewModel.shouldTriggerAutoMigration(
                activeSource = SourceType.GOOGLE_DRIVE,
                hasCredentials = true,
                activeFolderId = activeId,
                syncedFolderId = activeId,
                driveSongsCount = 3999
            )
        )
        assertFalse(
            KaraokeViewModel.shouldTriggerAutoMigration(
                activeSource = SourceType.LOCAL_SERVER,
                hasCredentials = true,
                activeFolderId = activeId,
                syncedFolderId = "",
                driveSongsCount = 3999
            )
        )
    }

    @Test
    fun roomCopyMigrationPreservesUserDataPurgesDuplicatesAndIsolatesLocalServer() {
        val tables = SimulatedRoomTables()

        val canonicalKinoId = GoogleDriveSyncManager.generateDeterministicSongId("кино | группа крови")
        val legacyKishId = "gdrive_old_file_kish_001"
        val localSongId = "local_song_abc"

        // Pre-populate legacy Room DB with bloated duplicates (>2 versions from old folders)
        tables.songs[canonicalKinoId] = SongEntity(
            id = canonicalKinoId,
            title = "Группа крови",
            artist = "Кино",
            coverUrl = "",
            category = "Google Drive",
            timesSung = 14,
            bestVersionId = "gdrive_ver_old_kino_1",
            normalizedKey = "кино | группа крови",
            createdAt = 100L
        )
        tables.songs[legacyKishId] = SongEntity(
            id = legacyKishId,
            title = "Лесник",
            artist = "Король и Шут",
            coverUrl = "",
            category = "Google Drive",
            timesSung = 9,
            bestVersionId = "gdrive_ver_old_kish_1",
            normalizedKey = "король и шут | лесник",
            createdAt = 200L
        )
        // Duplicate version records from previous broken syncs
        listOf("old_kino_1", "old_kino_2").forEach { fid ->
            tables.versions["gdrive_ver_$fid"] = KaraokeVersionEntity(
                id = "gdrive_ver_$fid", songId = canonicalKinoId, source = SourceType.GOOGLE_DRIVE,
                sourceVideoId = fid, title = "Группа крови", channelOrAuthor = "Кино",
                thumbnailUrl = "", durationSeconds = 0, videoUrl = "", embedUrl = "",
                quality = "1080p", karaokeScore = 0.95f, userRatingAverage = 5f, ratingCount = 1,
                isEmbeddable = true, verificationStatus = VerificationStatus.VERIFIED_KARAOKE,
                availabilityStatus = PlaybackAvailability.AVAILABLE, lastCheckedTs = 100L
            )
        }
        tables.versions["gdrive_ver_old_kish_1"] = KaraokeVersionEntity(
            id = "gdrive_ver_old_kish_1", songId = legacyKishId, source = SourceType.GOOGLE_DRIVE,
            sourceVideoId = "old_kish_1", title = "Лесник", channelOrAuthor = "Король и Шут",
            thumbnailUrl = "", durationSeconds = 0, videoUrl = "", embedUrl = "",
            quality = "1080p", karaokeScore = 0.95f, userRatingAverage = 5f, ratingCount = 1,
            isEmbeddable = true, verificationStatus = VerificationStatus.VERIFIED_KARAOKE,
            availabilityStatus = PlaybackAvailability.AVAILABLE, lastCheckedTs = 200L
        )

        // Independent LOCAL_SERVER song, version, and queue item
        tables.songs[localSongId] = SongEntity(
            id = localSongId, title = "Конь", artist = "Любэ", coverUrl = "",
            category = "Локальный сервер", timesSung = 3, bestVersionId = "local_ver_kon1",
            normalizedKey = "любэ | конь", createdAt = 300L
        )
        tables.versions["local_ver_kon1"] = KaraokeVersionEntity(
            id = "local_ver_kon1", songId = localSongId, source = SourceType.LOCAL_SERVER,
            sourceVideoId = "kon1", title = "Конь", channelOrAuthor = "Любэ",
            thumbnailUrl = "", durationSeconds = 0, videoUrl = "http://192.168.31.100:8080/media/kon.mp4",
            embedUrl = "http://192.168.31.100:8080/media/kon.mp4", quality = "1080p",
            karaokeScore = 0.95f, userRatingAverage = 5f, ratingCount = 1,
            isEmbeddable = true, verificationStatus = VerificationStatus.VERIFIED_KARAOKE,
            availabilityStatus = PlaybackAvailability.AVAILABLE, lastCheckedTs = 300L
        )

        // User Favorites, History, and Queue before migration
        tables.favorites.addAll(listOf(canonicalKinoId, legacyKishId))
        tables.history.add(PlaybackHistoryEntity(1L, canonicalKinoId, "gdrive_ver_old_kino_1", "Группа крови", "Кино", "Валера", SourceType.GOOGLE_DRIVE))
        tables.history.add(PlaybackHistoryEntity(2L, legacyKishId, "gdrive_ver_old_kish_1", "Лесник", "Король и Шут", "Гость", SourceType.GOOGLE_DRIVE))
        tables.queue.add(QueueItemEntity(1L, canonicalKinoId, "Группа крови", "Кино", "", "gdrive_ver_old_kino_1", "Валера", 0, QueueStatus.CURRENT))
        tables.queue.add(QueueItemEntity(2L, legacyKishId, "Лесник", "Король и Шут", "", "gdrive_ver_old_kish_1", "Гость", 1, QueueStatus.WAITING))
        tables.queue.add(QueueItemEntity(3L, localSongId, "Конь", "Любэ", "", "local_ver_kon1", "Валера", 2, QueueStatus.WAITING))

        // Run migration sync with new Google Drive file IDs
        val newDriveFiles = listOf(
            GoogleDriveRepository.DriveFileItem("new_kino_4k", "Кино - Группа крови 4K.mp4"),
            GoogleDriveRepository.DriveFileItem("new_kish_hd", "Король и Шут - Лесник.mp4")
        )
        applyDriveSyncTransaction(tables, newDriveFiles)

        val expectedKishId = GoogleDriveSyncManager.generateDeterministicSongId("король и шут | лесник")

        // Verify stale old Google Drive versions were purged (no 8000+ bloat!)
        val driveVersions = tables.versions.values.filter { it.source == SourceType.GOOGLE_DRIVE }
        assertEquals(2, driveVersions.size)
        assertTrue(tables.versions.containsKey("gdrive_ver_new_kino_4k"))
        assertTrue(tables.versions.containsKey("gdrive_ver_new_kish_hd"))
        assertFalse(tables.versions.containsKey("gdrive_ver_old_kino_1"))
        assertFalse(tables.versions.containsKey("gdrive_ver_old_kish_1"))

        // Verify LOCAL_SERVER was completely untouched
        assertTrue(tables.songs.containsKey(localSongId))
        assertTrue(tables.versions.containsKey("local_ver_kon1"))
        assertEquals("local_ver_kon1", tables.queue[2].selectedVersionId)

        // Verify user stats, favorites, history, and queue rebinding
        assertEquals(14, tables.songs[canonicalKinoId]?.timesSung)
        assertEquals(9, tables.songs[expectedKishId]?.timesSung)
        assertEquals(setOf(canonicalKinoId, expectedKishId), tables.favorites)
        assertEquals(expectedKishId, tables.history[1].songId)
        assertEquals("gdrive_ver_new_kino_4k", tables.history[0].versionId)
        assertEquals("gdrive_ver_new_kish_hd", tables.history[1].versionId)
        assertEquals("gdrive_ver_new_kino_4k", tables.queue[0].selectedVersionId)
        assertEquals(expectedKishId, tables.queue[1].songId)
        assertEquals("gdrive_ver_new_kish_hd", tables.queue[1].selectedVersionId)

        // Run second sync (idempotency check)
        val snapshotSongs = tables.songs.size
        val snapshotVersions = tables.versions.size
        val plan2 = applyDriveSyncTransaction(tables, newDriveFiles)
        assertEquals(snapshotSongs, tables.songs.size)
        assertEquals(snapshotVersions, tables.versions.size)
        assertEquals(0, plan2.migrations.size)
    }
}
