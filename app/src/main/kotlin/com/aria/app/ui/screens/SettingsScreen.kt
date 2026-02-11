package com.aria.app.ui.screens

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aria.app.BuildConfig
import com.aria.app.data.model.AppState
import com.aria.app.ui.components.LogDisplay
import com.aria.app.ui.components.StatusCard
import com.aria.app.ui.components.TerminalProgressBar

@Composable
fun CollapsibleSection(
    title: String,
    defaultExpanded: Boolean = false,
    content: @Composable () -> Unit
) {
    var isExpanded by remember { mutableStateOf(defaultExpanded) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { isExpanded = !isExpanded }
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "─── $title",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.primary
            )
            Icon(
                imageVector = if (isExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = if (isExpanded) "Collapse" else "Expand",
                tint = MaterialTheme.colorScheme.primary
            )
        }

        AnimatedVisibility(
            visible = isExpanded,
            enter = expandVertically(),
            exit = shrinkVertically()
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                content()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: AppState,
    onNavigateBack: () -> Unit,
    onSelectVault: () -> Unit,
    onSyncAll: () -> Unit,
    onCheckUpdate: () -> Unit,
    onInstallUpdate: () -> Unit,
    onPermissionsResult: () -> Unit,
    onClearLogs: () -> Unit,
    onUpdateServerUrlChange: (String) -> Unit = {}
) {
    val smsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        onPermissionsResult()
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        onPermissionsResult()
    }

    val callLogPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        onPermissionsResult()
    }

    val sendSmsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        onPermissionsResult()
    }

    val recordAudioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        onPermissionsResult()
    }

    val bluetoothPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        onPermissionsResult()
    }

    BackHandler(onBack = onNavigateBack)

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Settings",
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
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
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
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Permissions Section
            CollapsibleSection(
                title = "Permissions",
                defaultExpanded = false
            ) {
                // Vault Status Card
                StatusCard(
                    title = "Sync Folder",
                    status = state.vaultDisplayPath,
                    isPositive = state.vaultUri != null
                ) {
                    Button(onClick = onSelectVault) {
                        Text(if (state.vaultUri != null) "Change" else "Select")
                    }
                }

                // SMS Permission Status
                StatusCard(
                    title = "SMS Access",
                    status = when {
                        state.hasSmsPermission && state.hasReceiveSmsPermission -> "Granted"
                        state.hasSmsPermission -> "Read only (no receive)"
                        else -> "Not granted"
                    },
                    isPositive = state.hasSmsPermission && state.hasReceiveSmsPermission
                ) {
                    if (!state.hasSmsPermission || !state.hasReceiveSmsPermission) {
                        Button(onClick = {
                            smsPermissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.READ_SMS,
                                    Manifest.permission.RECEIVE_SMS
                                )
                            )
                        }) {
                            Text("Grant")
                        }
                    }
                }

                // Contacts Permission Status
                StatusCard(
                    title = "Contacts Access",
                    status = if (state.hasContactsPermission) "Granted" else "Not granted",
                    isPositive = state.hasContactsPermission
                ) {
                    if (!state.hasContactsPermission) {
                        Button(onClick = {
                            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                        }) {
                            Text("Grant")
                        }
                    }
                }

                // Call Log Access Status
                StatusCard(
                    title = "Call Log Access",
                    status = if (state.hasCallLogPermission) "Granted" else "Not granted",
                    isPositive = state.hasCallLogPermission
                ) {
                    if (!state.hasCallLogPermission) {
                        Button(onClick = {
                            callLogPermissionLauncher.launch(Manifest.permission.READ_CALL_LOG)
                        }) {
                            Text("Grant")
                        }
                    }
                }

                // Send SMS Permission Status (for gateway)
                StatusCard(
                    title = "Send SMS",
                    status = if (state.hasSendSmsPermission) "Granted" else "Not granted",
                    isPositive = state.hasSendSmsPermission
                ) {
                    if (!state.hasSendSmsPermission) {
                        Button(onClick = {
                            sendSmsPermissionLauncher.launch(Manifest.permission.SEND_SMS)
                        }) {
                            Text("Grant")
                        }
                    }
                }

                // Record Audio Permission Status
                StatusCard(
                    title = "Record Audio",
                    status = if (state.hasRecordAudioPermission) "Granted" else "Not granted",
                    isPositive = state.hasRecordAudioPermission
                ) {
                    if (!state.hasRecordAudioPermission) {
                        Button(onClick = {
                            recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }) {
                            Text("Grant")
                        }
                    }
                }

                // Bluetooth Permission Status (for Pendant)
                StatusCard(
                    title = "Bluetooth",
                    status = when {
                        state.hasBluetoothScanPermission && state.hasBluetoothConnectPermission -> "Granted"
                        state.hasBluetoothScanPermission -> "Scan only"
                        state.hasBluetoothConnectPermission -> "Connect only"
                        else -> "Not granted"
                    },
                    isPositive = state.hasBluetoothScanPermission && state.hasBluetoothConnectPermission
                ) {
                    if (!state.hasBluetoothScanPermission || !state.hasBluetoothConnectPermission) {
                        Button(onClick = {
                            bluetoothPermissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.BLUETOOTH_SCAN,
                                    Manifest.permission.BLUETOOTH_CONNECT
                                )
                            )
                        }) {
                            Text("Grant")
                        }
                    }
                }
            }

            // Terminal-style divider
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(MaterialTheme.colorScheme.outline)
            )

            // Updates Section
            CollapsibleSection(
                title = "Updates",
                defaultExpanded = false
            ) {
                var urlText by remember(state.updateServerUrl) { mutableStateOf(state.updateServerUrl) }
                OutlinedTextField(
                    value = urlText,
                    onValueChange = { newUrl ->
                        urlText = newUrl
                        onUpdateServerUrlChange(newUrl)
                    },
                    label = { Text("Update Server URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline
                    )
                )

                StatusCard(
                    title = "Updates",
                    status = when {
                        state.isDownloadingUpdate -> "Downloading... ${(state.downloadProgress * 100).toInt()}%"
                        state.isCheckingForUpdate -> "Checking..."
                        state.cachedApkFile != null && state.updateAvailable != null -> "v${state.updateAvailable.versionName} ready"
                        state.updateAvailable != null -> "v${state.updateAvailable.versionName} available"
                        else -> "Up to date"
                    },
                    isPositive = state.updateAvailable == null && !state.isCheckingForUpdate && !state.isDownloadingUpdate
                ) {
                    if (state.updateAvailable != null && !state.isDownloadingUpdate) {
                        Button(onClick = onInstallUpdate) {
                            Text("Install")
                        }
                    } else if (!state.isDownloadingUpdate) {
                        Button(
                            onClick = onCheckUpdate,
                            enabled = !state.isCheckingForUpdate
                        ) {
                            Text("Check")
                        }
                    }
                }

                // Show download progress below the card
                if (state.isDownloadingUpdate) {
                    TerminalProgressBar(
                        progress = state.downloadProgress,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(MaterialTheme.colorScheme.outline)
            )

            // Stats Section
            CollapsibleSection(
                title = "Stats",
                defaultExpanded = false
            ) {
                StatusCard(
                    title = "Contacts",
                    status = "${state.contactRelationships.size} contacts",
                    isPositive = true
                ) {}
                StatusCard(
                    title = "Messages",
                    status = "${state.totalMessagesSynced} synced",
                    isPositive = true
                ) {}
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(MaterialTheme.colorScheme.outline)
            )

            // Debug Section
            CollapsibleSection(
                title = "Debug",
                defaultExpanded = false
            ) {
                LogDisplay(logs = state.logMessages, onClear = onClearLogs)
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(MaterialTheme.colorScheme.outline)
            )

            // Sync Button at the bottom
            Button(
                onClick = onSyncAll,
                enabled = state.vaultUri != null && state.hasSmsPermission,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Sync All")
            }

            Spacer(modifier = Modifier.height(16.dp))

            // App Version
            Text(
                text = "v${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
        }
    }
}
