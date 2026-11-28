package com.karaoke.tv.presentation

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.karaoke.tv.data.local.CategoryCatalogue
import com.karaoke.tv.data.local.KaraokeDatabase
import com.karaoke.tv.data.local.entity.FavoriteEntity
import com.karaoke.tv.data.local.entity.PlaybackHistoryEntity
import com.karaoke.tv.data.local.entity.toDomain
import com.karaoke.tv.data.remote.gdrive.EncryptedKeyStoreManager
import com.karaoke.tv.data.remote.gdrive.GoogleDriveRepository
import com.karaoke.tv.data.remote.gdrive.GoogleDriveSyncManager
import com.karaoke.tv.data.remote.gdrive.GoogleServiceAccountAuthManager
import com.karaoke.tv.data.remote.local.LocalServerRepository
import com.karaoke.tv.data.repository.QueueRepositoryImpl
import com.karaoke.tv.data.repository.RatingRepositoryImpl
import com.karaoke.tv.domain.model.KaraokeVersion
import com.karaoke.tv.domain.model.PlaybackAvailability
import com.karaoke.tv.domain.model.QueueItem
import com.karaoke.tv.domain.model.RatingReason
import com.karaoke.tv.domain.model.Song
import com.karaoke.tv.domain.model.SourceType
import com.karaoke.tv.domain.model.VerificationStatus
import com.karaoke.tv.domain.repository.QueueRepository
import com.karaoke.tv.domain.repository.RatingRepository
import com.karaoke.tv.domain.source.KaraokeSource
import com.karaoke.tv.domain.source.SourceManager
import com.karaoke.tv.domain.usecase.RankingPreferences
import com.karaoke.tv.domain.usecase.SearchKaraokeUseCase
import com.karaoke.tv.presentation.screens.MockPopularItem
import com.karaoke.tv.server.PhoneServerManager
import com.karaoke.tv.soundcore.AudioOutputStatus
import com.karaoke.tv.soundcore.SoundcoreManager
import com.karaoke.tv.update.AppUpdateInfo
import com.karaoke.tv.update.UpdateManager
import com.karaoke.tv.update.UpdateStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.util.Log

data class UiState(
    val selectedNavIndex: Int = 0,
    val searchQuery: String = "",
    val searchResults: List<Song> = emptyList(),
    val isSearching: Boolean = false,
    val sourceFilter: SourceType? = SourceType.GOOGLE_DRIVE,
    val sourcePriority: SourceType = SourceType.GOOGLE_DRIVE,
    val searchHistory: List<String> = emptyList(),
    val sourceErrors: Map<SourceType, String> = emptyMap(),
    val selectedSongForDetails: Song? = null,
    val activePlayingItem: QueueItem? = null,
    val isPlayerOpen: Boolean = false,
    val isPartyMode: Boolean = false,
    val enableAnimations: Boolean = true,
    val performanceHistory: List<String> = emptyList(),
    val audioStatus: AudioOutputStatus = AudioOutputStatus(false, "", false, ""),
    val latencyOffsetMs: Int = 0,
    // Source & Cloud Configuration State
    val activeSource: SourceType = SourceType.GOOGLE_DRIVE,
    val isGoogleDriveConnected: Boolean = false,
    val googleDriveAccountEmail: String = "",
    val googleDriveFolderId: String = KaraokeViewModel.DEFAULT_GOOGLE_DRIVE_FOLDER_ID,
    val googleDriveFolderName: String = "Караоке",
    val totalDriveFilesCount: Int = 0,
    val totalDriveSongsCount: Int = 0,
    val lastDriveSyncTime: Long = 0L,
    val driveConnectionStatusText: String = "",
    val isSyncingGoogleDrive: Boolean = false,
    val syncProgressText: String = "",
    // Local Server State
    val localServerUrl: String = "http://192.168.31.100:8080",
    val totalLocalSongsCount: Int = 0,
    val localServerStatusText: String = "",
    val isSyncingLocalServer: Boolean = false,
    // OTA Update State
    val updateInfo: AppUpdateInfo? = null,
    val updateStatus: UpdateStatus = UpdateStatus.Idle,
    val showUpdateDialog: Boolean = false,
    val currentAppVersion: String = "",
    val customManifestUrl: String = "",
    val searchSuggestions: List<Song> = emptyList(),
    val songsByCategory: Map<String, List<Song>> = emptyMap()
)

class KaraokeViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "KaraokeViewModel"
        const val DEFAULT_GOOGLE_DRIVE_FOLDER_ID = "1eig1Ukqq3lL42i1cwsmDs5BKJEnB8v9J"
        const val DEFAULT_LOCAL_SERVER_URL = "http://192.168.31.100:8080"
        private val LEGACY_RETIRED_FOLDER_IDS = setOf(
            "1c4A8nQFB4lF-QayBn8bELY1X__twQLXC",
            "1he2TGzuf0AYD4567ZG24hVwiguQv7a92"
        )
        private const val PREF_ACTIVE_SOURCE = "active_source_type"
        private const val PREF_GDRIVE_FOLDER_ID = "gdrive_folder_id"
        private const val PREF_GDRIVE_SYNCED_FOLDER_ID = "gdrive_synced_folder_id"
        private const val PREF_GDRIVE_FOLDER_NAME = "gdrive_folder_name"
        private const val PREF_GDRIVE_LAST_SYNC_TS = "gdrive_last_sync_ts"
        private const val PREF_GDRIVE_TOTAL_FILES = "gdrive_total_files"
        private const val PREF_LOCAL_SERVER_URL = "local_server_url"

        /**
         * Resolves effective cloud folder ID, transparently migrating retired/legacy IDs
         * to the active Google Drive folder on first launch after update.
         */
        internal fun resolveEffectiveFolderId(persistedFolderId: String?): String {
            val trimmed = persistedFolderId?.trim().orEmpty()
            return if (trimmed.isBlank() || trimmed in LEGACY_RETIRED_FOLDER_IDS) {
                DEFAULT_GOOGLE_DRIVE_FOLDER_ID
            } else {
                trimmed
            }
        }

        /**
         * Determines whether startup must run a safe migration/sync for the active Google Drive folder.
         */
        internal fun shouldTriggerAutoMigration(
            activeSource: SourceType,
            hasCredentials: Boolean,
            activeFolderId: String,
            syncedFolderId: String?,
            driveSongsCount: Int
        ): Boolean {
            if (activeSource != SourceType.GOOGLE_DRIVE || !hasCredentials) return false
            return driveSongsCount == 0 || syncedFolderId.orEmpty() != activeFolderId
        }
    }

    private val db = KaraokeDatabase.getInstance(application)
    val queueRepository: QueueRepository = QueueRepositoryImpl(db)
    val ratingRepository: RatingRepository = RatingRepositoryImpl(db)
    val soundcoreManager = SoundcoreManager(application)
    val updateManager = UpdateManager(application)

    // Google Drive & Local Server Backend Services
    val googleAuthManager = GoogleServiceAccountAuthManager()
    val googleDriveRepo = GoogleDriveRepository(googleAuthManager)
    val googleSyncManager = GoogleDriveSyncManager(db, googleDriveRepo)
    val localServerRepo = LocalServerRepository(db)

    private val prefs = application.getSharedPreferences("karaoke_tv_prefs", Application.MODE_PRIVATE)

    private var savedActiveSource: SourceType
        get() = when (prefs.getString(PREF_ACTIVE_SOURCE, SourceType.GOOGLE_DRIVE.name)) {
            SourceType.LOCAL_SERVER.name -> SourceType.LOCAL_SERVER
            else -> SourceType.GOOGLE_DRIVE
        }
        set(v) = prefs.edit().putString(PREF_ACTIVE_SOURCE, v.name).apply()

    private var savedFolderId: String
        get() {
            val raw = prefs.getString(PREF_GDRIVE_FOLDER_ID, null)
            val resolved = resolveEffectiveFolderId(raw)
            if (raw != resolved) {
                prefs.edit().putString(PREF_GDRIVE_FOLDER_ID, resolved).apply()
            }
            return resolved
        }
        set(v) = prefs.edit().putString(PREF_GDRIVE_FOLDER_ID, v).apply()

    private var savedSyncedFolderId: String
        get() = prefs.getString(PREF_GDRIVE_SYNCED_FOLDER_ID, "").orEmpty()
        set(v) = prefs.edit().putString(PREF_GDRIVE_SYNCED_FOLDER_ID, v).apply()

    private var savedFolderName: String
        get() = prefs.getString(PREF_GDRIVE_FOLDER_NAME, "Караоке")
            ?.takeIf { it.isNotBlank() } ?: "Караоке"
        set(v) = prefs.edit().putString(PREF_GDRIVE_FOLDER_NAME, v).apply()

    private var savedLastDriveSyncTs: Long
        get() = prefs.getLong(PREF_GDRIVE_LAST_SYNC_TS, 0L)
        set(v) = prefs.edit().putLong(PREF_GDRIVE_LAST_SYNC_TS, v).apply()

    private var savedTotalDriveFiles: Int
        get() = prefs.getInt(PREF_GDRIVE_TOTAL_FILES, 0)
        set(v) = prefs.edit().putInt(PREF_GDRIVE_TOTAL_FILES, v).apply()

    private var savedLocalServerUrl: String
        get() = prefs.getString(PREF_LOCAL_SERVER_URL, DEFAULT_LOCAL_SERVER_URL)
            ?.takeIf { it.isNotBlank() } ?: DEFAULT_LOCAL_SERVER_URL
        set(v) = prefs.edit().putString(PREF_LOCAL_SERVER_URL, v).apply()

    private var latencyOffset: Int
        get() = prefs.getInt(SoundcoreManager.PREF_KEY_LATENCY_OFFSET, 0)
        set(v) = prefs.edit().putInt(SoundcoreManager.PREF_KEY_LATENCY_OFFSET, v).apply()

    private val sources: Map<SourceType, KaraokeSource> = emptyMap()

    val sourceManager = SourceManager(sources)
    val searchUseCase = SearchKaraokeUseCase(sourceManager, db)

    val phoneServerManager = PhoneServerManager(
        context = application,
        queueRepository = queueRepository,
        ratingRepository = ratingRepository,
        searchUseCase = searchUseCase,
        db = db,
        activeSourceProvider = { _uiState.value.activeSource },
        onPlayerAction = { action ->
            when (action) {
                "skip" -> skipCurrentSong()
                "pause" -> { /* Handled via UI */ }
                "play" -> resumeCurrentPlayback()
            }
        }
    )

    private val _uiState = MutableStateFlow(
        UiState(
            latencyOffsetMs = latencyOffset,
            activeSource = savedActiveSource,
            sourcePriority = savedActiveSource,
            sourceFilter = savedActiveSource,
            googleDriveFolderId = savedFolderId,
            googleDriveFolderName = savedFolderName,
            totalDriveFilesCount = savedTotalDriveFiles,
            lastDriveSyncTime = savedLastDriveSyncTs,
            localServerUrl = savedLocalServerUrl,
            audioStatus = soundcoreManager.checkAudioOutput(),
            currentAppVersion = updateManager.getCurrentVersionName(),
            customManifestUrl = updateManager.customManifestUrl
        )
    )
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    val queueFlow = queueRepository.getQueueFlow().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val favoriteIdsFlow = db.favoriteDao().getFavoriteSongIdsFlow().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val playbackHistorySongs: StateFlow<List<Song>> = combine(
        db.historyDao().getRecentHistory(100),
        _uiState.map { it.activeSource }.distinctUntilChanged()
    ) { entities, activeSource ->
        val seenSongIds = mutableSetOf<String>()
        val distinctEntities = entities.filter { seenSongIds.add(it.songId) }
        distinctEntities.mapNotNull { entity ->
            val dbSong = db.songDao().getSongById(entity.songId)
            val versions = db.karaokeVersionDao()
                .getVersionsForSongBySource(entity.songId, activeSource)
                .map { it.toDomain() }
            if (versions.isEmpty() && entity.source != activeSource) {
                return@mapNotNull null
            }
            if (dbSong != null) {
                Song(
                    id = dbSong.id,
                    title = dbSong.title,
                    artist = dbSong.artist,
                    coverUrl = dbSong.coverUrl,
                    category = dbSong.category,
                    versions = versions.ifEmpty {
                        if (activeSource == SourceType.GOOGLE_DRIVE) {
                            listOf(createDriveVersion(entity.songId, entity.versionId, entity.title, entity.artist))
                        } else emptyList()
                    },
                    bestVersionId = versions.firstOrNull()?.id ?: entity.versionId
                )
            } else {
                val fallbackVersions = if (activeSource == SourceType.GOOGLE_DRIVE && entity.source == SourceType.GOOGLE_DRIVE) {
                    listOf(createDriveVersion(entity.songId, entity.versionId, entity.title, entity.artist))
                } else emptyList()
                Song(
                    id = entity.songId,
                    title = entity.title,
                    artist = entity.artist,
                    coverUrl = "",
                    category = "История",
                    versions = fallbackVersions,
                    bestVersionId = fallbackVersions.firstOrNull()?.id
                )
            }
        }
    }
        .flowOn(Dispatchers.IO)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val favoriteSongs: StateFlow<List<Song>> = combine(
        db.favoriteDao().getFavoriteSongIdsFlow(),
        _uiState.map { it.activeSource }.distinctUntilChanged()
    ) { ids, activeSource ->
        ids.mapNotNull { id ->
            val dbSong = db.songDao().getSongById(id) ?: return@mapNotNull null
            val versions = db.karaokeVersionDao()
                .getVersionsForSongBySource(id, activeSource)
                .map { it.toDomain() }
            if (versions.isEmpty()) return@mapNotNull null
            Song(
                id = dbSong.id,
                title = dbSong.title,
                artist = dbSong.artist,
                coverUrl = dbSong.coverUrl,
                category = dbSong.category,
                versions = versions,
                bestVersionId = versions.firstOrNull()?.id,
                isFavorite = true
            )
        }
    }
        .flowOn(Dispatchers.IO)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    private fun createDriveVersion(songId: String, versionId: String, title: String, artist: String): KaraokeVersion {
        val cleanVideoId = versionId.removePrefix("gdrive_ver_").removePrefix("gdrive_").removePrefix("local_").trim()
        val mediaUrl = if (cleanVideoId.isNotBlank()) "https://www.googleapis.com/drive/v3/files/$cleanVideoId?alt=media" else ""
        return KaraokeVersion(
            id = versionId.ifBlank { "gdrive_$songId" },
            songId = songId,
            source = SourceType.GOOGLE_DRIVE,
            sourceVideoId = cleanVideoId,
            title = "$artist — $title (Google Drive)",
            videoUrl = mediaUrl,
            embedUrl = mediaUrl,
            quality = "MP4 / HD",
            karaokeScore = 0.99f
        )
    }

    fun clearPlaybackHistory() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                db.historyDao().clearPlaybackHistory()
            }
        }
    }

    private val _popularSongs = MutableStateFlow<List<MockPopularItem>>(emptyList())
    val popularSongs: StateFlow<List<MockPopularItem>> = _popularSongs.asStateFlow()

    fun refreshPopularSongs() {
        val activeSource = _uiState.value.activeSource
        viewModelScope.launch {
            val dbSongs = withContext(Dispatchers.IO) {
                db.songDao().getSongsBySource(activeSource).shuffled().take(6)
            }
            if (dbSongs.isNotEmpty()) {
                val items = dbSongs.mapNotNull { songEntity ->
                    val versions = db.karaokeVersionDao().getVersionsForSongBySource(songEntity.id, activeSource)
                    val matchingVer = versions.firstOrNull() ?: return@mapNotNull null
                    MockPopularItem(
                        title = songEntity.title,
                        artist = songEntity.artist,
                        duration = "MP4",
                        songId = songEntity.id,
                        coverUrl = "",
                        source = activeSource,
                        sourceVideoId = matchingVer.sourceVideoId
                    )
                }
                _popularSongs.value = items
            } else {
                _popularSongs.value = CategoryCatalogue.getShuffledPopularKaraoke(6, activeSource)
            }
        }
    }

    fun refreshCategorySongs() {
        val activeSource = _uiState.value.activeSource
        viewModelScope.launch {
            val map = withContext(Dispatchers.IO) {
                CategoryCatalogue.getAllCategorySongs(db, activeSource)
            }
            _uiState.value = _uiState.value.copy(songsByCategory = map)
        }
    }

    init {
        phoneServerManager.start()
        refreshAudioStatus()
        loadSearchHistory()
        checkForUpdates(isAutoCheck = true)
        CategoryCatalogue.initDatabase(db)
        refreshCategorySongs()

        viewModelScope.launch {
            checkAndInitializeGoogleDrive()
        }

        // Periodic Soundcore BT state monitor
        viewModelScope.launch {
            while (true) {
                val status = soundcoreManager.checkAudioOutput()
                if (status != _uiState.value.audioStatus) {
                    _uiState.value = _uiState.value.copy(audioStatus = status)
                }
                kotlinx.coroutines.delay(10000)
            }
        }
    }

    private suspend fun checkAndInitializeGoogleDrive() {
        val hasCreds = withContext(Dispatchers.IO) {
            googleAuthManager.tryAutoLoadCredentials(getApplication())
        }
        val driveCount = withContext(Dispatchers.IO) {
            db.karaokeVersionDao().getUniqueSongCountBySource(SourceType.GOOGLE_DRIVE)
        }
        val localCount = withContext(Dispatchers.IO) {
            db.karaokeVersionDao().getUniqueSongCountBySource(SourceType.LOCAL_SERVER)
        }
        _uiState.value = _uiState.value.copy(
            isGoogleDriveConnected = hasCreds,
            googleDriveAccountEmail = googleAuthManager.clientEmail.orEmpty(),
            totalDriveSongsCount = driveCount,
            totalLocalSongsCount = localCount,
            driveConnectionStatusText = if (hasCreds) "Сервисный аккаунт подключён" else "Ключ не найден"
        )
        refreshPopularSongs()
        refreshCategorySongs()
        val activeFolderId = _uiState.value.googleDriveFolderId
        if (shouldTriggerAutoMigration(
                activeSource = _uiState.value.activeSource,
                hasCredentials = hasCreds,
                activeFolderId = activeFolderId,
                syncedFolderId = savedSyncedFolderId,
                driveSongsCount = driveCount
            )
        ) {
            Log.i(TAG, "Folder migration or initial sync required (synced='$savedSyncedFolderId' -> active='$activeFolderId'). Starting safe sync...")
            syncGoogleDrive(activeFolderId)
        }
    }

    // --- Search & Autocomplete ---

    fun onSearchQueryChanged(query: String) {
        _uiState.value = _uiState.value.copy(searchQuery = query)
        if (query.isBlank()) {
            _uiState.value = _uiState.value.copy(searchResults = emptyList(), searchSuggestions = emptyList())
            return
        }

        val activeSource = _uiState.value.activeSource
        viewModelScope.launch {
            val normalized = com.karaoke.tv.domain.engine.SongFilenameParser.normalize(query.trim())
            val matchedEntities = withContext(Dispatchers.IO) {
                db.songDao().searchSongsNormalizedBySource(normalized, activeSource).ifEmpty {
                    db.songDao().searchSongsBySource(query.trim(), activeSource)
                }
            }
            val mapped = matchedEntities.take(5).mapNotNull { entity ->
                val versions = db.karaokeVersionDao()
                    .getVersionsForSongBySource(entity.id, activeSource)
                    .map { it.toDomain() }
                if (versions.isEmpty()) return@mapNotNull null
                Song(
                    id = entity.id,
                    title = entity.title,
                    artist = entity.artist,
                    coverUrl = "",
                    category = entity.category,
                    versions = versions,
                    bestVersionId = versions.firstOrNull()?.id
                )
            }
            _uiState.value = _uiState.value.copy(searchSuggestions = mapped)
        }
    }

    fun executeSearch(query: String) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return

        val activeSource = _uiState.value.activeSource
        _uiState.value = _uiState.value.copy(isSearching = true, searchQuery = trimmed)
        viewModelScope.launch {
            val result = searchUseCase.execute(
                query = trimmed,
                sourceFilter = activeSource,
                rankingPreferences = RankingPreferences(preferredSource = activeSource)
            )
            _uiState.value = _uiState.value.copy(
                isSearching = false,
                searchResults = result.songs,
                sourceErrors = result.errorsBySource,
                searchSuggestions = emptyList()
            )
        }
    }

    fun triggerVoiceSearch(query: String) {
        _uiState.value = _uiState.value.copy(
            selectedNavIndex = 1,
            searchQuery = query
        )
        executeSearch(query)
    }

    // --- Navigation & Details ---

    fun selectNavIndex(index: Int) {
        _uiState.value = _uiState.value.copy(selectedNavIndex = index)
    }

    fun openSongDetails(song: Song) {
        _uiState.value = _uiState.value.copy(selectedSongForDetails = song)
    }

    fun closeSongDetails() {
        _uiState.value = _uiState.value.copy(selectedSongForDetails = null)
    }

    // --- Playback & Queue Management ---

    fun playSongVersion(song: Song, version: KaraokeVersion, participantName: String = "Гость") {
        playSongNow(song, version, participantName)
    }

    private suspend fun resolveVersionForActiveSource(
        song: Song,
        explicitVersion: KaraokeVersion?,
        activeSource: SourceType
    ): KaraokeVersion? {
        var candidate = explicitVersion?.takeIf { it.source == activeSource }
            ?: song.versions.firstOrNull { it.source == activeSource }
            ?: withContext(Dispatchers.IO) {
                db.karaokeVersionDao().getVersionsForSongBySource(song.id, activeSource).firstOrNull()?.toDomain()
            }

        if (candidate == null && activeSource == SourceType.GOOGLE_DRIVE) {
            val rawId = song.bestVersionId?.removePrefix("gdrive_ver_")?.removePrefix("gdrive_").orEmpty()
            if (rawId.isNotBlank() && !song.bestVersionId.orEmpty().startsWith("local_")) {
                candidate = KaraokeVersion(
                    id = "${song.id}_gdrive",
                    songId = song.id,
                    source = SourceType.GOOGLE_DRIVE,
                    sourceVideoId = rawId,
                    title = "${song.artist} — ${song.title}",
                    thumbnailUrl = song.coverUrl,
                    durationSeconds = 240,
                    quality = "MP4 / HD",
                    karaokeScore = 0.99f
                )
            }
        }

        if (candidate == null) return null

        val streamUrl = when (activeSource) {
            SourceType.GOOGLE_DRIVE -> {
                if (candidate.videoUrl.isNotBlank() && candidate.videoUrl.startsWith("http")) {
                    candidate.videoUrl
                } else {
                    "https://www.googleapis.com/drive/v3/files/${candidate.sourceVideoId}?alt=media"
                }
            }
            SourceType.LOCAL_SERVER -> {
                candidate.videoUrl.ifBlank { candidate.embedUrl }
            }
        }

        return candidate.copy(
            source = activeSource,
            videoUrl = streamUrl,
            embedUrl = streamUrl
        )
    }

    fun playSongNow(song: Song, version: KaraokeVersion? = null, participantName: String = "Гость") {
        viewModelScope.launch {
            val activeSource = _uiState.value.activeSource
            val effectiveVersion = resolveVersionForActiveSource(song, version, activeSource)
            if (effectiveVersion == null) {
                _uiState.value = _uiState.value.copy(
                    sourceErrors = mapOf(activeSource to "Трек «${song.title}» недоступен в источнике ${activeSource.displayName}. Смените источник в Настройках.")
                )
                return@launch
            }

            val item = queueRepository.playImmediately(song, effectiveVersion, participantName)

            _uiState.value = _uiState.value.copy(
                activePlayingItem = item,
                isPlayerOpen = true,
                selectedSongForDetails = null
            )
            phoneServerManager.updateCurrentPlayback(song.title, song.artist, participantName, true)

            db.historyDao().insertHistory(
                PlaybackHistoryEntity(
                    songId = song.id,
                    versionId = effectiveVersion.id,
                    title = song.title,
                    artist = song.artist,
                    participantName = participantName,
                    source = activeSource
                )
            )
            db.songDao().incrementTimesSung(song.id)
            db.participantDao().recordSongSung(participantName)
        }
    }

    fun addToQueue(song: Song, version: KaraokeVersion? = null, participantName: String = "Гость") {
        viewModelScope.launch {
            val activeSource = _uiState.value.activeSource
            val effectiveVersion = resolveVersionForActiveSource(song, version, activeSource)
            if (effectiveVersion == null) {
                _uiState.value = _uiState.value.copy(
                    sourceErrors = mapOf(activeSource to "Трек «${song.title}» недоступен в источнике ${activeSource.displayName}.")
                )
                return@launch
            }

            queueRepository.addToQueue(song, effectiveVersion, participantName)
            _uiState.value = _uiState.value.copy(selectedSongForDetails = null)
        }
    }

    fun resumeCurrentPlayback() {
        val current = queueFlow.value.firstOrNull()
        if (current != null) {
            _uiState.value = _uiState.value.copy(
                activePlayingItem = current,
                isPlayerOpen = true
            )
        }
    }

    fun closePlayer(removeFromQueue: Boolean = false, goToSearchIfEmptyQueue: Boolean = false) {
        viewModelScope.launch {
            val current = _uiState.value.activePlayingItem
            if (removeFromQueue && current != null) {
                queueRepository.removeFromQueue(current.id)
            }
            _uiState.value = _uiState.value.copy(
                isPlayerOpen = false,
                activePlayingItem = null,
                selectedNavIndex = 0
            )
            phoneServerManager.updateCurrentPlayback("", "", "", false)
        }
    }

    fun onSongEnded() {
        viewModelScope.launch {
            val current = _uiState.value.activePlayingItem
            if (current != null) {
                runCatching {
                    db.historyDao().insertHistory(
                        PlaybackHistoryEntity(
                            songId = current.songId,
                            versionId = current.selectedVersion?.id ?: current.selectedVersionId,
                            title = current.songTitle,
                            artist = current.songArtist,
                            participantName = current.participantName,
                            source = current.selectedVersion?.source ?: _uiState.value.activeSource,
                            playedAt = System.currentTimeMillis()
                        )
                    )
                    db.songDao().incrementTimesSung(current.songId)
                }
                queueRepository.removeFromQueue(current.id)
            }

            val remainingQueue = queueRepository.getQueue()
            val nextItem = remainingQueue.firstOrNull()

            if (nextItem != null) {
                _uiState.value = _uiState.value.copy(
                    activePlayingItem = nextItem,
                    isPlayerOpen = true
                )
                phoneServerManager.updateCurrentPlayback(nextItem.songTitle, nextItem.songArtist, nextItem.participantName, true)
            } else {
                _uiState.value = _uiState.value.copy(
                    isPlayerOpen = false,
                    activePlayingItem = null,
                    selectedNavIndex = 0
                )
                phoneServerManager.updateCurrentPlayback("", "", "", false)
            }
        }
    }

    fun skipCurrentSong() {
        onSongEnded()
    }

    fun switchActiveVersion(version: KaraokeVersion) {
        val current = _uiState.value.activePlayingItem ?: return
        val updated = current.copy(
            selectedVersionId = version.id,
            selectedVersion = version
        )
        _uiState.value = _uiState.value.copy(activePlayingItem = updated)
    }

    fun submitRating(versionId: String, stars: Int, reasons: List<RatingReason>) {
        viewModelScope.launch {
            ratingRepository.addRating(versionId, stars, reasons)
        }
    }

    fun toggleFavorite(song: Song) {
        viewModelScope.launch {
            val isFav = db.favoriteDao().isFavorite(song.id)
            if (isFav) {
                db.favoriteDao().removeFavorite(song.id)
            } else {
                db.favoriteDao().addFavorite(FavoriteEntity(song.id))
            }
        }
    }

    fun moveQueueUp(id: Long) = viewModelScope.launch { queueRepository.moveUp(id) }
    fun moveQueueDown(id: Long) = viewModelScope.launch { queueRepository.moveDown(id) }
    fun removeQueueItem(id: Long) = viewModelScope.launch { queueRepository.removeFromQueue(id) }
    fun clearQueue() = viewModelScope.launch { queueRepository.clearQueue() }

    fun selectActiveSource(source: SourceType) {
        if (_uiState.value.activeSource == source) return
        savedActiveSource = source
        CategoryCatalogue.clearCache()
        _uiState.value = _uiState.value.copy(
            activeSource = source,
            sourcePriority = source,
            sourceFilter = source,
            searchResults = emptyList(),
            searchSuggestions = emptyList(),
            sourceErrors = emptyMap()
        )
        refreshPopularSongs()
        refreshCategorySongs()
        val currentQuery = _uiState.value.searchQuery
        if (currentQuery.isNotBlank()) {
            executeSearch(currentQuery)
        }
    }

    fun setSourcePriority(source: SourceType?) {
        if (source != null) selectActiveSource(source)
    }

    fun setSelectedSource(source: SourceType) {
        selectActiveSource(source)
    }

    fun setSourceFilter(source: SourceType?) {
        if (source != null) selectActiveSource(source)
    }

    fun clearSuggestions() {
        _uiState.value = _uiState.value.copy(searchSuggestions = emptyList())
    }

    suspend fun getGoogleDriveAccessToken(forceRefresh: Boolean = false): String {
        return googleAuthManager.getAccessToken(forceRefresh)
    }

    fun testGoogleDriveConnection() {
        val folderId = _uiState.value.googleDriveFolderId
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(
                driveConnectionStatusText = "Проверка соединения с папкой..."
            )
            try {
                if (!googleAuthManager.hasCredentials()) {
                    withContext(Dispatchers.IO) {
                        googleAuthManager.tryAutoLoadCredentials(getApplication())
                    }
                }
                val meta = googleDriveRepo.getFolderMetadata(folderId)
                savedFolderName = meta.name
                _uiState.value = _uiState.value.copy(
                    isGoogleDriveConnected = true,
                    googleDriveAccountEmail = googleAuthManager.clientEmail.orEmpty(),
                    googleDriveFolderName = meta.name,
                    driveConnectionStatusText = "Подключено: папка «${meta.name}» доступна"
                )
            } catch (e: Exception) {
                Log.e(TAG, "Connection test error: ${e.message}", e)
                _uiState.value = _uiState.value.copy(
                    driveConnectionStatusText = "Ошибка доступа: ${e.localizedMessage ?: "Сбой соединения"}"
                )
            }
        }
    }

    fun updateGoogleDriveFolderId(newFolderId: String) {
        val cleanId = newFolderId.trim()
        if (cleanId.isBlank()) {
            _uiState.value = _uiState.value.copy(
                driveConnectionStatusText = "Folder ID не может быть пустым"
            )
            return
        }
        val previousFolderId = _uiState.value.googleDriveFolderId
        val previousFolderName = _uiState.value.googleDriveFolderName

        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(
                isSyncingGoogleDrive = true,
                driveConnectionStatusText = "Проверка доступа к папке $cleanId...",
                syncProgressText = "Проверка прав доступа..."
            )
            try {
                if (!googleAuthManager.hasCredentials()) {
                    withContext(Dispatchers.IO) {
                        googleAuthManager.tryAutoLoadCredentials(getApplication())
                    }
                }
                val meta = googleDriveRepo.getFolderMetadata(cleanId)
                savedFolderId = cleanId
                savedFolderName = meta.name
                _uiState.value = _uiState.value.copy(
                    googleDriveFolderId = cleanId,
                    googleDriveFolderName = meta.name,
                    driveConnectionStatusText = "Доступ подтверждён: «${meta.name}»"
                )
                performGoogleDriveSync(
                    folderId = cleanId,
                    rollbackFolderId = previousFolderId,
                    rollbackFolderName = previousFolderName
                )
            } catch (e: Exception) {
                Log.e(TAG, "Failed switching folder to $cleanId, rolling back to $previousFolderId", e)
                savedFolderId = previousFolderId
                savedFolderName = previousFolderName
                _uiState.value = _uiState.value.copy(
                    isSyncingGoogleDrive = false,
                    googleDriveFolderId = previousFolderId,
                    googleDriveFolderName = previousFolderName,
                    driveConnectionStatusText = "Откат к прежней папке: ${e.localizedMessage ?: "Нет доступа"}",
                    syncProgressText = "Ошибка смены папки (выполнен откат)"
                )
            }
        }
    }

    fun syncGoogleDrive(folderId: String = _uiState.value.googleDriveFolderId) {
        if (_uiState.value.isSyncingGoogleDrive) return
        viewModelScope.launch {
            performGoogleDriveSync(folderId = folderId, rollbackFolderId = null, rollbackFolderName = null)
        }
    }

    private suspend fun performGoogleDriveSync(
        folderId: String,
        rollbackFolderId: String?,
        rollbackFolderName: String?
    ) {
        _uiState.value = _uiState.value.copy(
            isSyncingGoogleDrive = true,
            syncProgressText = "Подключение к Google Диску..."
        )
        try {
            if (!googleAuthManager.hasCredentials()) {
                withContext(Dispatchers.IO) {
                    googleAuthManager.tryAutoLoadCredentials(getApplication())
                }
            }
            val meta = runCatching { googleDriveRepo.getFolderMetadata(folderId) }.getOrNull()
            if (meta != null) {
                savedFolderName = meta.name
            }

            val result = googleSyncManager.syncFolder(folderId) { progress ->
                _uiState.value = _uiState.value.copy(
                    syncProgressText = "Страница ${progress.currentPage} (${progress.totalScannedFiles} файлов)..."
                )
            }
            val uniqueCount = withContext(Dispatchers.IO) {
                db.karaokeVersionDao().getUniqueSongCountBySource(SourceType.GOOGLE_DRIVE)
            }
            val syncTs = System.currentTimeMillis()
            savedSyncedFolderId = folderId
            savedLastDriveSyncTs = syncTs
            savedTotalDriveFiles = result.totalDriveFiles

            CategoryCatalogue.clearCache()
            _uiState.value = _uiState.value.copy(
                isSyncingGoogleDrive = false,
                googleDriveFolderName = meta?.name ?: _uiState.value.googleDriveFolderName,
                syncProgressText = "Синхронизировано ${result.totalUniqueSongs} песен (${result.totalDriveFiles} MP4, удалено старых версий: ${result.removedStaleVersions})",
                totalDriveFilesCount = result.totalDriveFiles,
                totalDriveSongsCount = uniqueCount,
                lastDriveSyncTime = syncTs,
                isGoogleDriveConnected = true,
                googleDriveAccountEmail = googleAuthManager.clientEmail.orEmpty(),
                driveConnectionStatusText = "Синхронизация завершена"
            )
            refreshPopularSongs()
            refreshCategorySongs()
        } catch (e: Exception) {
            Log.e(TAG, "Google Drive sync error: ${e.message}", e)
            if (rollbackFolderId != null && rollbackFolderName != null) {
                savedFolderId = rollbackFolderId
                savedFolderName = rollbackFolderName
                _uiState.value = _uiState.value.copy(
                    isSyncingGoogleDrive = false,
                    googleDriveFolderId = rollbackFolderId,
                    googleDriveFolderName = rollbackFolderName,
                    driveConnectionStatusText = "Откат папки после ошибки: ${e.localizedMessage ?: "Сбой"}",
                    syncProgressText = "Ошибка синхронизации (выполнен откат): ${e.localizedMessage ?: "Сбой соединения"}"
                )
            } else {
                _uiState.value = _uiState.value.copy(
                    isSyncingGoogleDrive = false,
                    driveConnectionStatusText = "Ошибка: ${e.localizedMessage ?: "Сбой соединения"}",
                    syncProgressText = "Ошибка синхронизации: ${e.localizedMessage ?: "Сбой соединения"}"
                )
            }
        }
    }

    fun updateLocalServerUrl(url: String) {
        val clean = url.trim().trimEnd('/')
        if (clean.isBlank()) return
        savedLocalServerUrl = clean
        _uiState.value = _uiState.value.copy(localServerUrl = clean)
    }

    fun syncLocalServer() {
        if (_uiState.value.isSyncingLocalServer) return
        val url = _uiState.value.localServerUrl
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(
                isSyncingLocalServer = true,
                localServerStatusText = "Подключение к $url..."
            )
            try {
                val res = localServerRepo.syncCatalog(url)
                val localCount = withContext(Dispatchers.IO) {
                    db.karaokeVersionDao().getUniqueSongCountBySource(SourceType.LOCAL_SERVER)
                }
                CategoryCatalogue.clearCache()
                _uiState.value = _uiState.value.copy(
                    isSyncingLocalServer = false,
                    totalLocalSongsCount = localCount,
                    localServerStatusText = "Синхронизировано ${res.totalUniqueSongs} песен (${res.totalFiles} файлов)"
                )
                refreshPopularSongs()
                refreshCategorySongs()
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isSyncingLocalServer = false,
                    localServerStatusText = "Сервер недоступен: ${e.localizedMessage ?: "Нет связи"}"
                )
            }
        }
    }

    fun deleteGoogleDriveCredentials() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                EncryptedKeyStoreManager.deleteCredentials(getApplication())
                googleAuthManager.clearCredentials()
            }
            _uiState.value = _uiState.value.copy(
                isGoogleDriveConnected = false,
                googleDriveAccountEmail = "",
                syncProgressText = "Ключ удален из Keystore",
                totalDriveSongsCount = 0
            )
        }
    }

    // --- Settings & Diagnostics ---

    fun toggleAnimations() {
        val next = !_uiState.value.enableAnimations
        _uiState.value = _uiState.value.copy(enableAnimations = next)
    }

    fun clearSearchHistory() {
        viewModelScope.launch {
            db.historyDao().clearSearchHistory()
            _uiState.value = _uiState.value.copy(searchHistory = emptyList())
        }
    }

    private fun loadSearchHistory() {
        viewModelScope.launch {
            db.historyDao().getSearchHistory().collect { historyEntities ->
                _uiState.value = _uiState.value.copy(
                    searchHistory = historyEntities.map { it.query }
                )
            }
        }
    }

    fun resetDatabase() {
        viewModelScope.launch {
            db.clearAllTables()
            _uiState.value = _uiState.value.copy(
                searchResults = emptyList(),
                activePlayingItem = null,
                isPlayerOpen = false,
                totalDriveSongsCount = 0
            )
            if (_uiState.value.activeSource == SourceType.GOOGLE_DRIVE && googleAuthManager.hasCredentials()) {
                syncGoogleDrive(_uiState.value.googleDriveFolderId)
            }
        }
    }

    fun adjustLatency(deltaMs: Int) {
        val next = (_uiState.value.latencyOffsetMs + deltaMs).coerceIn(-500, 500)
        latencyOffset = next
        _uiState.value = _uiState.value.copy(latencyOffsetMs = next)
    }

    fun resetLatency() {
        latencyOffset = 0
        _uiState.value = _uiState.value.copy(latencyOffsetMs = 0)
    }

    fun refreshAudioStatus() {
        _uiState.value = _uiState.value.copy(audioStatus = soundcoreManager.checkAudioOutput())
    }

    // --- OTA Update Operations ---

    fun checkForUpdates(isAutoCheck: Boolean = false) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(updateStatus = UpdateStatus.Checking)
            val result = updateManager.checkForUpdates()
            if (result.hasUpdate && result.updateInfo != null) {
                val cached = updateManager.getCachedApk(result.updateInfo.version)
                val status = if (cached != null) {
                    UpdateStatus.ReadyToInstall(cached, result.updateInfo)
                } else {
                    UpdateStatus.UpdateAvailable(result.updateInfo)
                }
                _uiState.value = _uiState.value.copy(
                    updateInfo = result.updateInfo,
                    updateStatus = status,
                    showUpdateDialog = true
                )
            } else {
                if (isAutoCheck) {
                    _uiState.value = _uiState.value.copy(
                        updateStatus = UpdateStatus.Idle
                    )
                } else {
                    _uiState.value = _uiState.value.copy(
                        updateStatus = UpdateStatus.UpToDate(
                            result.errorMessage ?: "Установлена последняя версия Karaoke TV (${result.currentVersion})"
                        )
                    )
                }
            }
        }
    }

    fun startDownloadUpdate() {
        val info = _uiState.value.updateInfo ?: return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(
                updateStatus = UpdateStatus.Downloading(0f, 0L, 0L)
            )
            val downloadResult = updateManager.downloadApk(info.apkUrl) { progress, downloaded, total ->
                _uiState.value = _uiState.value.copy(
                    updateStatus = UpdateStatus.Downloading(progress, downloaded, total)
                )
            }

            downloadResult.fold(
                onSuccess = { apkFile ->
                    _uiState.value = _uiState.value.copy(
                        updateStatus = UpdateStatus.ReadyToInstall(apkFile, info)
                    )
                    installUpdate()
                },
                onFailure = { err ->
                    _uiState.value = _uiState.value.copy(
                        updateStatus = UpdateStatus.Error(
                            err.localizedMessage ?: "Ошибка скачивания обновления"
                        )
                    )
                }
            )
        }
    }

    fun installUpdate() {
        val apkFile = when (val s = _uiState.value.updateStatus) {
            is UpdateStatus.ReadyToInstall -> s.apkFile
            else -> updateManager.getCachedApk(_uiState.value.updateInfo?.version)
        }
        if (apkFile == null || !apkFile.exists()) {
            _uiState.value = _uiState.value.copy(
                updateStatus = UpdateStatus.Error("Файл обновления не найден на устройстве")
            )
            return
        }
        val result = updateManager.installApk(apkFile)
        result.onFailure { err ->
            _uiState.value = _uiState.value.copy(
                updateStatus = UpdateStatus.Error(err.localizedMessage ?: "Не удалось запустить установщик")
            )
        }
    }

    fun dismissUpdateDialog() {
        _uiState.value = _uiState.value.copy(showUpdateDialog = false)
    }

    fun openUpdateDialogManually() {
        if (_uiState.value.updateInfo != null) {
            _uiState.value = _uiState.value.copy(showUpdateDialog = true)
        } else {
            checkForUpdates(isAutoCheck = false)
        }
    }

    fun updateCustomManifestUrl(url: String) {
        updateManager.customManifestUrl = url
        _uiState.value = _uiState.value.copy(customManifestUrl = url)
    }
}
