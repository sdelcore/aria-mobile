package com.aria.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aria.app.data.model.AppState
import com.aria.app.data.model.ContactRelationship
import com.aria.app.ui.components.BrailleSpinner
import com.aria.app.ui.components.ContactsTab
import com.aria.app.ui.components.PendantTab
import com.aria.app.ui.components.RecordingTab

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    state: AppState,
    selectedTab: Int,
    onTabChange: (Int) -> Unit,
    onNavigateToSettings: () -> Unit,
    onSelectContact: (Long) -> Unit,
    onSaveQuickNotes: (ContactRelationship, String) -> Unit,
    onRefreshContacts: () -> Unit,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit,
    // Pendant callbacks
    onPendantScan: () -> Unit,
    onPendantConnect: (String) -> Unit,
    onPendantDisconnect: () -> Unit,
    onPendantDownload: () -> Unit,
    onPendantStartRecording: () -> Unit,
    onPendantStopRecording: () -> Unit,
    onPendantClearStorage: () -> Unit,
    onPendantLedBrightnessChange: (Int) -> Unit = {},
    onPendantVadThresholdChange: (Float) -> Unit = {}
) {
    val tabs = listOf("Record", "Pendant", "Contacts")

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "ARIA",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = ">",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                },
                actions = {
                    if (state.isSyncingMessages) {
                        BrailleSpinner(
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(end = 8.dp)
                        )
                    }
                    IconButton(onClick = onNavigateToSettings) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Settings",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            PrimaryTabRow(
                selectedTabIndex = selectedTab,
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface
            ) {
                tabs.forEachIndexed { index, title ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { onTabChange(index) },
                        text = {
                            Text(
                                title,
                                style = MaterialTheme.typography.labelLarge
                            )
                        },
                        icon = {
                            Icon(
                                imageVector = when (index) {
                                    0 -> Icons.Filled.Mic
                                    1 -> Icons.Filled.Memory
                                    else -> Icons.Filled.Person
                                },
                                contentDescription = title
                            )
                        },
                        selectedContentColor = MaterialTheme.colorScheme.primary,
                        unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            when (selectedTab) {
                0 -> RecordingTab(
                    isRecording = state.isRecording,
                    recordingDurationSeconds = state.recordingDurationSeconds,
                    hasPermission = state.hasRecordAudioPermission,
                    hasVault = state.vaultUri != null,
                    lastRecordingFilename = state.lastRecordingFilename,
                    recordingError = state.recordingError,
                    onStartRecording = onStartRecording,
                    onStopRecording = onStopRecording
                )
                1 -> PendantTab(
                    state = state.pendant,
                    hasPermissions = state.hasBluetoothScanPermission && state.hasBluetoothConnectPermission,
                    hasVault = state.vaultUri != null,
                    onScan = onPendantScan,
                    onConnect = onPendantConnect,
                    onDisconnect = onPendantDisconnect,
                    onDownload = onPendantDownload,
                    onStartRecording = onPendantStartRecording,
                    onStopRecording = onPendantStopRecording,
                    onClearStorage = onPendantClearStorage,
                    onOpenSettings = onNavigateToSettings,
                    onLedBrightnessChange = onPendantLedBrightnessChange,
                    onVadThresholdChange = onPendantVadThresholdChange
                )
                2 -> ContactsTab(
                    contacts = state.contactRelationships,
                    onSelectContact = onSelectContact,
                    isLoading = state.isContactsLoading,
                    onRefresh = onRefreshContacts
                )
            }
        }
    }
}
