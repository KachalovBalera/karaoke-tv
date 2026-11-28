package com.karaoke.tv.data.remote.gdrive

import com.karaoke.tv.data.local.entity.SongEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleDriveSyncIdempotencyTest {

    private fun driveFile(id: String, name: String) = GoogleDriveRepository.DriveFileItem(
        id = id,
        name = name,
        size = 10_000_000L,
        mimeType = "video/mp4"
    )

    @Test
    fun repeatedSyncProducesIdenticalSongAndVersionCountsWithoutDuplicates() {
        val files = listOf(
            driveFile("f1", "Кино - Группа крови.mp4"),
            driveFile("f2", "Кино - Группа крови 4K.mp4"),
            driveFile("f3", "Король и Шут - Лесник.mp4"),
            // Same file.id appearing again across pagination boundary must collapse cleanly
            driveFile("f1", "Кино - Группа крови.mp4")
        )

        val plan1 = GoogleDriveSyncManager.buildSyncPlan(files, emptyList(), nowMs = 1000L)
        assertEquals(3, plan1.uniqueInputFilesCount)
        assertEquals(2, plan1.songsToInsert.size)
        assertEquals(3, plan1.versionsToInsert.size)
        assertEquals(1, plan1.duplicateVersionsMerged)

        // Second sync with existing songs already in Room
        val existingWithStats = plan1.songsToInsert.map { it.copy(timesSung = 7) }
        val plan2 = GoogleDriveSyncManager.buildSyncPlan(files, existingWithStats, nowMs = 2000L)

        assertEquals(plan1.songsToInsert.size, plan2.songsToInsert.size)
        assertEquals(plan1.versionsToInsert.size, plan2.versionsToInsert.size)
        assertEquals(plan1.songsToInsert.map { it.id }, plan2.songsToInsert.map { it.id })
        assertTrue("All timesSung user statistics must be preserved", plan2.songsToInsert.all { it.timesSung == 7 })
        assertEquals("Re-syncing same canonical IDs needs zero migrations", 0, plan2.migrations.size)
    }

    @Test
    fun migratingToNewDriveFileIdsPreservesCanonicalSongIdAndQueuesLegacyMigration() {
        val canonicalKey = "кино | группа крови"
        val canonicalSongId = GoogleDriveSyncManager.generateDeterministicSongId(canonicalKey)

        // Simulate legacy Room row with old per-file songId ("gdrive_oldFile123")
        val legacySong = SongEntity(
            id = "gdrive_oldFile123",
            title = "Группа крови",
            artist = "Кино",
            coverUrl = "",
            category = "Google Drive",
            timesSung = 12,
            bestVersionId = "gdrive_ver_oldFile123",
            normalizedKey = canonicalKey,
            createdAt = 500L
        )

        val newDriveFiles = listOf(
            driveFile("newFolderFile999", "Кино - Группа крови.mp4")
        )

        val plan = GoogleDriveSyncManager.buildSyncPlan(newDriveFiles, listOf(legacySong), nowMs = 3000L)

        assertEquals(1, plan.songsToInsert.size)
        val migratedSong = plan.songsToInsert.first()
        assertEquals(canonicalSongId, migratedSong.id)
        assertEquals(12, migratedSong.timesSung)
        assertEquals(500L, migratedSong.createdAt)
        assertEquals("gdrive_ver_newFolderFile999", migratedSong.bestVersionId)

        assertEquals(1, plan.migrations.size)
        assertEquals("gdrive_oldFile123", plan.migrations.first().oldSongId)
        assertEquals(canonicalSongId, plan.migrations.first().newSongId)
        assertEquals("gdrive_ver_newFolderFile999", plan.migrations.first().newBestVersionId)
    }
}
