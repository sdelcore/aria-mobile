package com.aria.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.aria.app.sync.SyncService
import com.aria.app.ui.screens.ContactDetailScreen
import com.aria.app.ui.screens.MainScreen
import com.aria.app.ui.screens.SettingsScreen
import com.aria.app.ui.theme.AriaTheme
import com.aria.app.viewmodel.MainViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private val folderPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        uri?.let { viewModel.setVaultUri(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Start foreground sync service
        SyncService.start(this)

        setContent {
            AriaTheme {
                val state by viewModel.state.collectAsState()
                var showSettings by remember { mutableStateOf(false) }
                var selectedContactId by remember { mutableStateOf<Long?>(null) }
                var selectedTab by remember { mutableIntStateOf(0) }

                when {
                    selectedContactId != null -> ContactDetailScreen(
                        relationship = state.contactRelationships.find { it.contactId == selectedContactId },
                        onBack = { selectedContactId = null },
                        onSave = { relationship ->
                            viewModel.saveContactRelationship(relationship)
                        }
                    )
                    showSettings -> SettingsScreen(
                        state = state,
                        onNavigateBack = { showSettings = false },
                        onSelectVault = { folderPickerLauncher.launch(null) },
                        onSyncAll = { viewModel.syncAll() },
                        onCheckUpdate = { viewModel.checkForUpdate() },
                        onInstallUpdate = { viewModel.downloadAndInstallUpdate() },
                        onPermissionsResult = { viewModel.refreshState() },
                        onClearLogs = { viewModel.clearLogs() },
                        onUpdateServerUrlChange = { viewModel.setUpdateServerUrl(it) }
                    )
                    else -> {
                        // Background actions when switching tabs
                        LaunchedEffect(selectedTab) {
                            // Tab-specific actions
                            when (selectedTab) {
                                1 -> { // Pendant tab - auto-connect if not connected
                                    if (!state.pendant.isConnected && !state.pendant.isConnecting) {
                                        viewModel.autoConnectToPendant()
                                    }
                                }
                            }
                        }

                        MainScreen(
                            state = state,
                            selectedTab = selectedTab,
                            onTabChange = { selectedTab = it },
                            onNavigateToSettings = { showSettings = true },
                            onSelectContact = { contactId -> selectedContactId = contactId },
                            onSaveQuickNotes = { contact, notes ->
                                viewModel.saveContactRelationship(contact.copy(notes = notes))
                            },
                            onRefreshContacts = { viewModel.syncAll() },
                            onStartRecording = { viewModel.startRecording() },
                            onStopRecording = { viewModel.stopRecording() },
                            // Pendant callbacks
                            onPendantScan = { viewModel.startPendantScan() },
                            onPendantConnect = { address -> viewModel.connectToPendant(address) },
                            onPendantDisconnect = { viewModel.disconnectFromPendant() },
                            onPendantDownload = { viewModel.downloadPendantAudio() },
                            onPendantStartRecording = { viewModel.startPendantRecording() },
                            onPendantStopRecording = { viewModel.stopPendantRecording() },
                            onPendantClearStorage = { viewModel.clearPendantStorage() },
                            onPendantLedBrightnessChange = { brightness -> viewModel.setPendantLedBrightness(brightness) },
                            onPendantVadThresholdChange = { threshold -> viewModel.setPendantVadThreshold(threshold) }
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshState()
    }
}
