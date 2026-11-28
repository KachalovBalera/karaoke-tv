package com.karaoke.tv.presentation.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.karaoke.tv.domain.model.SourceType
import com.karaoke.tv.presentation.components.TvButton
import com.karaoke.tv.presentation.theme.AccentPink
import com.karaoke.tv.presentation.theme.BackgroundDark
import com.karaoke.tv.presentation.theme.GoldStar
import com.karaoke.tv.presentation.theme.NeonCyan
import com.karaoke.tv.presentation.theme.PrimaryPurple
import com.karaoke.tv.presentation.theme.PrimaryPurpleGlow
import com.karaoke.tv.presentation.theme.SecondaryCyan
import com.karaoke.tv.presentation.theme.SuccessGreen
import com.karaoke.tv.presentation.theme.SurfaceCard
import com.karaoke.tv.presentation.theme.TextMuted
import com.karaoke.tv.presentation.theme.TextPrimary
import com.karaoke.tv.presentation.theme.TextSecondary
import com.karaoke.tv.update.AppUpdateInfo
import com.karaoke.tv.update.UpdateStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen(
    // Source Selection & Cloud Props
    activeSource: SourceType = SourceType.GOOGLE_DRIVE,
    onSelectActiveSource: (SourceType) -> Unit = {},
    // Google Drive Props
    isGoogleDriveConnected: Boolean = false,
    googleDriveAccountEmail: String = "",
    googleDriveFolderId: String = "",
    googleDriveFolderName: String = "Караоке",
    totalDriveFilesCount: Int = 0,
    totalDriveSongsCount: Int = 0,
    lastDriveSyncTime: Long = 0L,
    driveConnectionStatusText: String = "",
    isSyncingGoogleDrive: Boolean = false,
    syncProgressText: String = "",
    onSyncGoogleDrive: () -> Unit = {},
    onTestGoogleDriveConnection: () -> Unit = {},
    onUpdateGoogleDriveFolderId: (String) -> Unit = {},
    onDeleteGoogleDriveKey: () -> Unit = {},
    // Local Server Props
    localServerUrl: String = "",
    totalLocalSongsCount: Int = 0,
    localServerStatusText: String = "",
    isSyncingLocalServer: Boolean = false,
    onUpdateLocalServerUrl: (String) -> Unit = {},
    onSyncLocalServer: () -> Unit = {},
    // Optimization & Maintenance Props
    enableAnimations: Boolean,
    onToggleAnimations: () -> Unit,
    onClearSearchHistory: () -> Unit,
    onResetDatabase: () -> Unit,
    // OTA Update Props
    currentAppVersion: String,
    updateStatus: UpdateStatus,
    updateInfo: AppUpdateInfo?,
    customManifestUrl: String,
    onCustomManifestUrlChange: (String) -> Unit,
    onCheckForUpdates: () -> Unit,
    onOpenUpdateDialog: () -> Unit
) {
    var showChangeFolderDialog by remember { mutableStateOf(false) }
    var folderIdInput by remember(googleDriveFolderId) { mutableStateOf(googleDriveFolderId) }
    var showChangeLocalUrlDialog by remember { mutableStateOf(false) }
    var localUrlInput by remember(localServerUrl) { mutableStateOf(localServerUrl) }

    val formattedSyncTime = remember(lastDriveSyncTime) {
        if (lastDriveSyncTime <= 0L) {
            "Ещё не выполнялась"
        } else {
            SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(lastDriveSyncTime))
        }
    }

    if (showChangeFolderDialog) {
        AlertDialog(
            onDismissRequest = { showChangeFolderDialog = false },
            containerColor = SurfaceCard,
            title = {
                Text(
                    text = "Изменить Google Drive Folder ID",
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Перед применением приложение проверит доступ к новой папке. Если доступа нет или папка в корзине, прежняя конфигурация сохранится автоматически.",
                        color = TextSecondary,
                        fontSize = 13.sp
                    )
                    OutlinedTextField(
                        value = folderIdInput,
                        onValueChange = { folderIdInput = it },
                        label = { Text("Folder ID папки Google Drive") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = NeonCyan,
                            unfocusedBorderColor = PrimaryPurpleGlow
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TvButton(
                    text = "Проверить и применить",
                    onClick = {
                        showChangeFolderDialog = false
                        onUpdateGoogleDriveFolderId(folderIdInput)
                    },
                    isPrimary = true
                )
            },
            dismissButton = {
                TvButton(
                    text = "Отмена",
                    onClick = { showChangeFolderDialog = false },
                    isPrimary = false
                )
            }
        )
    }

    if (showChangeLocalUrlDialog) {
        AlertDialog(
            onDismissRequest = { showChangeLocalUrlDialog = false },
            containerColor = SurfaceCard,
            title = {
                Text(
                    text = "Адрес локального сервера Windows",
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                OutlinedTextField(
                    value = localUrlInput,
                    onValueChange = { localUrlInput = it },
                    label = { Text("URL (например http://192.168.31.100:8080)") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = NeonCyan,
                        unfocusedBorderColor = PrimaryPurpleGlow
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TvButton(
                    text = "Сохранить и синхронизировать",
                    onClick = {
                        showChangeLocalUrlDialog = false
                        onUpdateLocalServerUrl(localUrlInput)
                        onSyncLocalServer()
                    },
                    isPrimary = true
                )
            },
            dismissButton = {
                TvButton(
                    text = "Отмена",
                    onClick = { showChangeLocalUrlDialog = false },
                    isPrimary = false
                )
            }
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(BackgroundDark)
            .padding(horizontal = 44.dp, vertical = 24.dp),
        contentPadding = PaddingValues(bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(imageVector = Icons.Default.Settings, contentDescription = null, tint = PrimaryPurple, modifier = Modifier.size(34.dp))
                Spacer(modifier = Modifier.width(14.dp))
                Text(
                    text = "НАСТРОЙКИ СИСТЕМЫ",
                    color = PrimaryPurple,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.sp
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Karaoke TV v$currentAppVersion • Активный источник видео: ${activeSource.displayName}",
                color = TextSecondary,
                fontSize = 17.sp
            )
        }

        // Section 0: Strict Active Source Switcher (GOOGLE_DRIVE vs LOCAL_SERVER)
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(SurfaceCard)
                    .border(1.5.dp, PrimaryPurpleGlow, RoundedCornerShape(16.dp))
                    .padding(20.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "ИСТОЧНИК ВИДЕО (СТРОГАЯ ИЗОЛЯЦИЯ)",
                        color = TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Каталог, поиск и очередь используют строго выбранный источник без смешивания. При недоступности источника выберите другой вручную.",
                        color = TextSecondary,
                        fontSize = 14.sp
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        TvButton(
                            text = "Google Drive (${totalDriveSongsCount})",
                            onClick = { onSelectActiveSource(SourceType.GOOGLE_DRIVE) },
                            isPrimary = activeSource == SourceType.GOOGLE_DRIVE,
                            leadingIcon = {
                                Icon(Icons.Default.CloudDownload, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                            }
                        )
                        TvButton(
                            text = "Локальный сервер (${totalLocalSongsCount})",
                            onClick = { onSelectActiveSource(SourceType.LOCAL_SERVER) },
                            isPrimary = activeSource == SourceType.LOCAL_SERVER,
                            leadingIcon = {
                                Icon(Icons.Default.Storage, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                            }
                        )
                    }
                }
            }
        }

        // Section 1: Google Drive Cloud Source Details & Folder Configuration
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(SurfaceCard)
                    .border(
                        width = if (activeSource == SourceType.GOOGLE_DRIVE) 2.dp else 1.dp,
                        color = if (activeSource == SourceType.GOOGLE_DRIVE) NeonCyan else PrimaryPurpleGlow.copy(alpha = 0.4f),
                        shape = RoundedCornerShape(16.dp)
                    )
                    .padding(24.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(imageVector = Icons.Default.CloudDownload, contentDescription = null, tint = SuccessGreen, modifier = Modifier.size(26.dp))
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = "НАСТРОЙКИ GOOGLE DRIVE",
                                color = TextPrimary,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (activeSource == SourceType.GOOGLE_DRIVE) Color(0xFF1EA362) else Color(0xFF334155))
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = if (activeSource == SourceType.GOOGLE_DRIVE) "АКТИВЕН" else "РЕЗЕРВ",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    // Connection & Folder Info Card
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isGoogleDriveConnected) Color(0xFF0F2B1F) else Color(0xFF2E2210))
                            .border(
                                1.5.dp,
                                if (isGoogleDriveConnected) SuccessGreen.copy(alpha = 0.7f) else GoldStar.copy(alpha = 0.7f),
                                RoundedCornerShape(10.dp)
                            )
                            .padding(16.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (isGoogleDriveConnected) Icons.Default.CheckCircle else Icons.Default.Key,
                                    contentDescription = null,
                                    tint = if (isGoogleDriveConnected) SuccessGreen else GoldStar,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = if (isGoogleDriveConnected) {
                                        "Подключено: $googleDriveAccountEmail"
                                    } else {
                                        "Ключ сервисного аккаунта не загружен"
                                    },
                                    color = Color.White,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(imageVector = Icons.Default.Folder, contentDescription = null, tint = NeonCyan, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Папка: «$googleDriveFolderName» • Folder ID: $googleDriveFolderId",
                                    color = NeonCyan,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }

                            Text(
                                text = "MP4 файлов: $totalDriveFilesCount • Уникальных песен: $totalDriveSongsCount • Последняя синхр.: $formattedSyncTime",
                                color = TextSecondary,
                                fontSize = 13.sp
                            )

                            val statusLine = syncProgressText.ifBlank { driveConnectionStatusText }
                            if (statusLine.isNotBlank()) {
                                Text(
                                    text = "Статус: $statusLine",
                                    color = Color(0xFFE2E8F0),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    // Action buttons
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        TvButton(
                            text = if (isSyncingGoogleDrive) "Синхронизация..." else "Синхронизировать",
                            onClick = onSyncGoogleDrive,
                            isPrimary = true,
                            leadingIcon = {
                                Icon(Icons.Default.Refresh, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                            }
                        )

                        TvButton(
                            text = "Проверить соединение",
                            onClick = onTestGoogleDriveConnection,
                            isPrimary = false
                        )

                        TvButton(
                            text = "Изменить Folder ID",
                            onClick = {
                                folderIdInput = googleDriveFolderId
                                showChangeFolderDialog = true
                            },
                            isPrimary = false,
                            leadingIcon = {
                                Icon(Icons.Default.Edit, contentDescription = null, tint = NeonCyan, modifier = Modifier.size(18.dp))
                            }
                        )

                        if (isGoogleDriveConnected) {
                            TvButton(
                                text = "Удалить ключ",
                                onClick = onDeleteGoogleDriveKey,
                                isPrimary = false,
                                leadingIcon = {
                                    Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = AccentPink, modifier = Modifier.size(18.dp))
                                }
                            )
                        }
                    }
                }
            }
        }

        // Section 1B: Local HTTP Media Server (Windows Archive)
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(SurfaceCard)
                    .border(
                        width = if (activeSource == SourceType.LOCAL_SERVER) 2.dp else 1.dp,
                        color = if (activeSource == SourceType.LOCAL_SERVER) NeonCyan else Color(0xFF26203D),
                        shape = RoundedCornerShape(16.dp)
                    )
                    .padding(20.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "ЛОКАЛЬНЫЙ HTTP-СЕРВЕР WINDOWS",
                            color = TextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (activeSource == SourceType.LOCAL_SERVER) Color(0xFF0284C7) else Color(0xFF334155))
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = if (activeSource == SourceType.LOCAL_SERVER) "АКТИВЕН" else "РЕЗЕРВ",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Text(
                        text = "Адрес: $localServerUrl • Уникальных песен в каталоге: $totalLocalSongsCount" +
                            if (localServerStatusText.isNotBlank()) "\n$localServerStatusText" else "",
                        color = TextSecondary,
                        fontSize = 13.sp
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvButton(
                            text = if (isSyncingLocalServer) "Синхронизация..." else "Синхронизировать ПК",
                            onClick = onSyncLocalServer,
                            isPrimary = activeSource == SourceType.LOCAL_SERVER
                        )
                        TvButton(
                            text = "Изменить адрес ПК",
                            onClick = {
                                localUrlInput = localServerUrl
                                showChangeLocalUrlDialog = true
                            },
                            isPrimary = false
                        )
                    }
                }
            }
        }

        // Section 2: Performance & Optimization
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(SurfaceCard)
                    .padding(18.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(imageVector = Icons.Default.Speed, contentDescription = null, tint = AccentPink, modifier = Modifier.size(20.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Производительность и оптимизация ТВ",
                            color = TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "Плавные анимации и эффекты свечения",
                                color = TextPrimary,
                                fontSize = 14.sp
                            )
                            Text(
                                text = "Рекомендуется оставить включенным для Allwinner H618",
                                color = TextMuted,
                                fontSize = 12.sp
                            )
                        }

                        TvButton(
                            text = if (enableAnimations) "ВКЛЮЧЕНО" else "ОТКЛЮЧЕНО",
                            onClick = onToggleAnimations,
                            isPrimary = enableAnimations
                        )
                    }
                }
            }
        }

        // Section 3: OTA Updates
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(SurfaceCard)
                    .padding(18.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(imageVector = Icons.Default.Download, contentDescription = null, tint = SecondaryCyan, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Обновление по воздуху (OTA)",
                                color = TextPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        Text(
                            text = "Версия v$currentAppVersion",
                            color = PrimaryPurpleGlow,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Text(
                        text = "Приложение автоматически проверяет наличие свежих релизов с GitHub при каждом запуске. Также можно выполнить поиск вручную.",
                        color = TextSecondary,
                        fontSize = 13.sp
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TvButton(
                            text = when (updateStatus) {
                                is UpdateStatus.Checking -> "Проверка..."
                                else -> "Проверить обновление"
                            },
                            onClick = onCheckForUpdates,
                            isPrimary = false
                        )

                        if (updateInfo != null) {
                            TvButton(
                                text = "Доступна v${updateInfo.version}!",
                                onClick = onOpenUpdateDialog,
                                isPrimary = true
                            )
                        }
                    }
                }
            }
        }

        // Section 4: Maintenance & Reset
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(SurfaceCard)
                    .padding(18.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(imageVector = Icons.Default.Storage, contentDescription = null, tint = AccentPink, modifier = Modifier.size(20.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Обслуживание и хранилище Room",
                            color = TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        TvButton(
                            text = "Очистить историю поиска",
                            onClick = onClearSearchHistory,
                            isPrimary = false
                        )

                        TvButton(
                            text = "Сбросить базу песен",
                            onClick = onResetDatabase,
                            isPrimary = false
                        )
                    }
                }
            }
        }
    }
}
