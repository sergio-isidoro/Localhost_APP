package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.BabyFeedData
import com.example.data.model.BabyFeedUser
import com.example.data.model.ServerDataRecord
import com.example.data.model.ServerInstance
import com.example.data.model.ServerUser
import com.example.server.SiteUploadedFile
import com.example.ui.components.Formatters
import com.example.data.settings.UiDensity
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.CoralError
import com.example.ui.theme.EmeraldPulse
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.LocalUiDensity
import com.example.ui.viewmodel.MainViewModel
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

@Composable
fun StorageScreen(
    viewModel: MainViewModel,
    isWideLayout: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val strings = LocalAppStrings.current
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val hostedUsers by viewModel.hostedUsers.collectAsStateWithLifecycle()
    val hostedRecords by viewModel.hostedRecords.collectAsStateWithLifecycle()
    val sessions by viewModel.activeSessions.collectAsStateWithLifecycle()
    val bfUsers by viewModel.babyFeedUsers.collectAsStateWithLifecycle()
    val bfData by viewModel.babyFeedData.collectAsStateWithLifecycle()
    val bfSessions by viewModel.babyFeedSessions.collectAsStateWithLifecycle()
    val bfUserFolders by viewModel.babyFeedUserFolders.collectAsStateWithLifecycle()
    val uploadedFiles by viewModel.siteUploadedFiles.collectAsStateWithLifecycle()

    var selectedServerFilter by remember { mutableStateOf<String?>(null) }
    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Dados JSON, 1 = Logins, 2 = Ficheiros
    var showCreateRecordDialog by remember { mutableStateOf(false) }
    var showCreateUserDialog by remember { mutableStateOf(false) }
    var inspectingRecord by remember { mutableStateOf<ServerDataRecord?>(null) }
    var inspectingBabyFeedData by remember { mutableStateOf<BabyFeedData?>(null) }
    var editingRecord by remember { mutableStateOf<ServerDataRecord?>(null) }
    var editingBabyFeedData by remember { mutableStateOf<BabyFeedData?>(null) }
    var resettingUser by remember { mutableStateOf<ServerUser?>(null) }
    var resettingBabyFeedUser by remember { mutableStateOf<BabyFeedUser?>(null) }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) viewModel.exportBackupToUri(uri)
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importBackupFromUri(uri)
    }

    val serverMap = remember(servers) { servers.associateBy { it.id } }
    val selectedFolderKey = remember(selectedServerFilter, serverMap) {
        selectedServerFilter?.let { serverMap[it]?.folderUri }?.let { viewModel.normalizeFolderKey(it) }
    }

    val filteredRecords = remember(hostedRecords, selectedServerFilter, selectedFolderKey, serverMap) {
        if (selectedServerFilter == null) {
            hostedRecords
        } else {
            hostedRecords.filter { rec ->
                rec.serverId == selectedServerFilter ||
                    (selectedFolderKey != null &&
                        serverMap[rec.serverId]?.folderUri?.let { viewModel.normalizeFolderKey(it) } == selectedFolderKey)
            }
        }
    }
    val filteredUsers = remember(hostedUsers, selectedServerFilter, selectedFolderKey, serverMap) {
        if (selectedServerFilter == null) {
            hostedUsers
        } else {
            hostedUsers.filter { u ->
                u.serverId == selectedServerFilter ||
                    (selectedFolderKey != null &&
                        serverMap[u.serverId]?.folderUri?.let { viewModel.normalizeFolderKey(it) } == selectedFolderKey)
            }
        }
    }
    val showGlobalApi = remember(selectedServerFilter, serverMap) {
        selectedServerFilter == null || (serverMap[selectedServerFilter]?.babyFeedApiEnabled == true)
    }
    val visibleBfData = remember(bfData, showGlobalApi, selectedFolderKey, bfUserFolders) {
        if (!showGlobalApi) emptyList()
        else if (selectedFolderKey == null) bfData
        else bfData.filter { d ->
            val folders = bfUserFolders[d.username]
            folders == null || selectedFolderKey in folders
        }
    }
    val visibleBfUsers = remember(bfUsers, showGlobalApi, selectedFolderKey, bfUserFolders) {
        if (!showGlobalApi) emptyList()
        else if (selectedFolderKey == null) bfUsers
        else bfUsers.filter { u ->
            val folders = bfUserFolders[u.username]
            folders == null || selectedFolderKey in folders
        }
    }
    val filteredUploadedFiles = remember(uploadedFiles, selectedFolderKey) {
        if (selectedFolderKey == null) {
            uploadedFiles
        } else {
            uploadedFiles.filter { viewModel.normalizeFolderKey(it.siteFolderUri) == selectedFolderKey }
        }
    }
    val activeSessionUsers = remember(sessions) {
        sessions.filter { it.expiresAt > System.currentTimeMillis() }
            .map { "${it.serverId}:${it.username}" }
            .toSet()
    }
    val bfSessionActiveUsers = remember(bfSessions) {
        val cutoff = System.currentTimeMillis() - 365L * 24L * 60L * 60L * 1000L
        bfSessions.filter { it.seen >= cutoff }.map { it.username }.toSet()
    }
    val totalRecordsCount = filteredRecords.size + visibleBfData.size
    val totalUsersCount = filteredUsers.size + visibleBfUsers.size
    val totalFilesCount = filteredUploadedFiles.size

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        floatingActionButton = {
            if (servers.isNotEmpty() && selectedTab != 2) {
                FloatingActionButton(
                    onClick = {
                        if (selectedTab == 0) showCreateRecordDialog = true else showCreateUserDialog = true
                    },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.testTag(if (selectedTab == 0) "add_record_fab" else "add_user_fab")
                ) {
                    Icon(
                        imageVector = if (selectedTab == 0) Icons.Filled.Add else Icons.Filled.PersonAdd,
                        contentDescription = if (selectedTab == 0) strings.stNewRecordFabDesc else strings.stNewUserFabDesc
                    )
                }
            }
        }
    ) { innerPadding ->
        val density = LocalUiDensity.current
        val hPad = if (density == UiDensity.COMPACT) 8.dp else 10.dp
        val cardGap = if (density == UiDensity.COMPACT) 6.dp else 7.dp
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = hPad)
        ) {
            Spacer(modifier = Modifier.height(if (density == UiDensity.COMPACT) 4.dp else 6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = strings.stTitle,
                        style = MaterialTheme.typography.headlineMedium
                    )
                    Text(
                        text = String.format(Locale.US, strings.stSummaryCountsFmt, totalRecordsCount, totalUsersCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilledTonalIconButton(
                        onClick = { importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                        modifier = Modifier.testTag("import_backup_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Upload,
                            contentDescription = strings.stImportBackupDesc
                        )
                    }
                    FilledTonalIconButton(
                        onClick = { exportBackupLauncher.launch("localhost-backup.json") },
                        modifier = Modifier.testTag("export_backup_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Download,
                            contentDescription = strings.stExportBackupDesc
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Tab Switcher: Dados vs Logins vs Ficheiros
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("storage_tab_selector")
            ) {
                val tabs = listOf(
                    String.format(Locale.US, strings.stTabJsonFmt, totalRecordsCount),
                    String.format(Locale.US, strings.stTabLoginsFmt, totalUsersCount),
                    String.format(Locale.US, strings.stTabFilesFmt, totalFilesCount)
                )
                tabs.forEachIndexed { idx, label ->
                    val tag = when (idx) {
                        0 -> "tab_data_records"
                        1 -> "tab_user_logins"
                        else -> "tab_uploaded_files"
                    }
                    SegmentedButton(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        shape = SegmentedButtonDefaults.itemShape(idx, tabs.size),
                        modifier = Modifier.testTag(tag)
                    ) {
                        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            if (servers.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = selectedServerFilter == null,
                        onClick = { selectedServerFilter = null },
                        label = { Text(strings.all) },
                        modifier = Modifier.testTag("storage_filter_all")
                    )
                    servers.forEach { srv ->
                        FilterChip(
                            selected = selectedServerFilter == srv.id,
                            onClick = { selectedServerFilter = srv.id },
                            label = { Text(srv.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.testTag("storage_filter_${srv.id}")
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (servers.isEmpty() && totalRecordsCount == 0 && totalUsersCount == 0 && totalFilesCount == 0) {
                EmptyStorageNotice(
                    title = strings.stEmptyNoServersTitle,
                    subtitle = strings.stEmptyNoServersSub
                )
            } else if (selectedTab == 0) {
                if (totalRecordsCount == 0) {
                    EmptyStorageNotice(
                        title = strings.stEmptyRecordsTitle,
                        subtitle = strings.stEmptyRecordsSub
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(if (isWideLayout) 2 else 1),
                        verticalArrangement = Arrangement.spacedBy(cardGap),
                        horizontalArrangement = Arrangement.spacedBy(cardGap),
                        contentPadding = PaddingValues(bottom = 76.dp)
                    ) {
                        items(
                            items = visibleBfData,
                            key = { "bf_${it.username}" }
                        ) { bf ->
                            BabyFeedDataCard(
                                data = bf,
                                onInspect = { inspectingBabyFeedData = bf },
                                onEdit = { editingBabyFeedData = bf },
                                onCopy = {
                                    val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cb.setPrimaryClip(ClipData.newPlainText("JSON", bf.json))
                                    Toast.makeText(context, strings.stJsonCopied, Toast.LENGTH_SHORT).show()
                                },
                                onDelete = { viewModel.deleteBabyFeedData(bf.username, selectedServerFilter) }
                            )
                        }
                        items(
                            items = filteredRecords,
                            key = { "${it.serverId}_${it.collection}_${it.recordKey}" }
                        ) { record ->
                            DataRecordCard(
                                record = record,
                                serverName = serverMap[record.serverId]?.name ?: strings.stServerFallback,
                                onInspect = { inspectingRecord = record },
                                onEdit = { editingRecord = record },
                                onCopy = {
                                    val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cb.setPrimaryClip(ClipData.newPlainText("JSON", record.payloadJson))
                                    Toast.makeText(context, strings.stJsonCopied, Toast.LENGTH_SHORT).show()
                                },
                                onDelete = {
                                    viewModel.deleteHostedRecord(record.serverId, record.collection, record.recordKey)
                                }
                            )
                        }
                    }
                }
            } else if (selectedTab == 1) {
                if (totalUsersCount == 0) {
                    EmptyStorageNotice(
                        title = strings.stEmptyUsersTitle,
                        subtitle = strings.stEmptyUsersSub
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(if (isWideLayout) 2 else 1),
                        verticalArrangement = Arrangement.spacedBy(cardGap),
                        horizontalArrangement = Arrangement.spacedBy(cardGap),
                        contentPadding = PaddingValues(bottom = 76.dp)
                    ) {
                        items(
                            items = visibleBfUsers,
                            key = { "bf_user_${it.username}" }
                        ) { bfUser ->
                            BabyFeedAccountCard(
                                user = bfUser,
                                hasActiveSession = bfUser.username in bfSessionActiveUsers,
                                onResetPassword = { resettingBabyFeedUser = bfUser },
                                onDelete = { viewModel.deleteBabyFeedUser(bfUser.username, selectedServerFilter) }
                            )
                        }
                        items(
                            items = filteredUsers,
                            key = { "${it.serverId}_${it.username}" }
                        ) { user ->
                            UserAccountCard(
                                user = user,
                                serverName = serverMap[user.serverId]?.name ?: strings.stServerFallback,
                                hasActiveSession = "${user.serverId}:${user.username}" in activeSessionUsers,
                                onResetPassword = { resettingUser = user },
                                onDelete = {
                                    viewModel.deleteHostedUser(user.serverId, user.username)
                                }
                            )
                        }
                    }
                }
            } else {
                if (filteredUploadedFiles.isEmpty()) {
                    EmptyStorageNotice(
                        title = strings.stEmptyFilesTitle,
                        subtitle = strings.stEmptyFilesSub
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(if (isWideLayout) 2 else 1),
                        verticalArrangement = Arrangement.spacedBy(cardGap),
                        horizontalArrangement = Arrangement.spacedBy(cardGap),
                        contentPadding = PaddingValues(bottom = 24.dp)
                    ) {
                        items(
                            items = filteredUploadedFiles,
                            key = { "${it.siteFolderUri}_${it.owner}_${it.relativeName}" }
                        ) { file ->
                            UploadedFileCard(
                                file = file,
                                onDelete = {
                                    viewModel.deleteSiteUploadedFile(
                                        siteFolderUri = file.siteFolderUri,
                                        owner = file.owner,
                                        relativeName = file.relativeName
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showCreateRecordDialog && servers.isNotEmpty()) {
        val defaultServerId = selectedServerFilter ?: servers.first().id
        CreateRecordDialog(
            servers = servers,
            initialServerId = defaultServerId,
            onDismiss = { showCreateRecordDialog = false },
            onSave = { srvId, col, key, json ->
                viewModel.saveHostedRecord(srvId, col, key, json)
                showCreateRecordDialog = false
            }
        )
    }

    if (showCreateUserDialog && servers.isNotEmpty()) {
        val defaultServerId = selectedServerFilter ?: servers.first().id
        CreateUserDialog(
            servers = servers,
            initialServerId = defaultServerId,
            onDismiss = { showCreateUserDialog = false },
            onSaveHosted = { srvId, user, pass, display, role ->
                viewModel.createHostedUser(srvId, user, pass, display, role)
                showCreateUserDialog = false
            },
            onSaveBabyFeed = { user, pass ->
                viewModel.createOrUpdateBabyFeedUser(user, pass, overwrite = false, targetServerId = selectedServerFilter)
                showCreateUserDialog = false
            }
        )
    }

    inspectingRecord?.let { rec ->
        AlertDialog(
            onDismissRequest = { inspectingRecord = null },
            title = { Text("${rec.collection} / ${rec.recordKey}") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = String.format(Locale.US, strings.stRecordServerPrefixFmt, serverMap[rec.serverId]?.name ?: rec.serverId),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    if (!rec.ownerUsername.isNullOrBlank()) {
                        Text(
                            text = String.format(Locale.US, strings.stAuthorPrefixFmt, rec.ownerUsername),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Text(
                            text = rec.payloadJson,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp)
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        inspectingRecord = null
                        editingRecord = rec
                    }
                ) {
                    Text(strings.edit)
                }
            },
            dismissButton = {
                TextButton(onClick = { inspectingRecord = null }) {
                    Text(strings.close)
                }
            }
        )
    }

    inspectingBabyFeedData?.let { bf ->
        AlertDialog(
            onDismissRequest = { inspectingBabyFeedData = null },
            title = { Text("/api • @${bf.username}") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = String.format(Locale.US, strings.stRevSharedFmt, bf.rev),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Text(
                            text = bf.json.take(4000),
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp)
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        inspectingBabyFeedData = null
                        editingBabyFeedData = bf
                    }
                ) {
                    Text(strings.edit)
                }
            },
            dismissButton = {
                TextButton(onClick = { inspectingBabyFeedData = null }) {
                    Text(strings.close)
                }
            }
        )
    }

    editingRecord?.let { rec ->
        EditJsonDialog(
            title = String.format(Locale.US, strings.stEditRecordTitleFmt, rec.collection, rec.recordKey),
            subtitle = "${String.format(Locale.US, strings.stRecordServerPrefixFmt, serverMap[rec.serverId]?.name ?: rec.serverId)} (/_api)",
            initialJson = rec.payloadJson,
            requireJsonObject = false,
            onDismiss = { editingRecord = null },
            onSave = { updatedJson ->
                viewModel.saveHostedRecord(rec.serverId, rec.collection, rec.recordKey, updatedJson)
                editingRecord = null
            }
        )
    }

    editingBabyFeedData?.let { bf ->
        EditJsonDialog(
            title = strings.stEditApiDataTitle,
            subtitle = String.format(Locale.US, strings.stCurrentRevFmt, bf.username, bf.rev),
            initialJson = bf.json,
            requireJsonObject = true,
            onDismiss = { editingBabyFeedData = null },
            onSave = { updatedJson ->
                viewModel.updateBabyFeedData(bf.username, updatedJson, selectedServerFilter)
                editingBabyFeedData = null
            }
        )
    }

    resettingUser?.let { user ->
        ResetPasswordDialog(
            username = user.username,
            protocolLabel = "/_api • ${serverMap[user.serverId]?.name ?: user.serverId}",
            minPasswordLength = 4,
            onDismiss = { resettingUser = null },
            onConfirm = { newPass ->
                viewModel.resetHostedUserPassword(
                    serverId = user.serverId,
                    username = user.username,
                    displayName = user.displayName,
                    role = user.role,
                    newPassword = newPass
                )
                resettingUser = null
            }
        )
    }

    resettingBabyFeedUser?.let { bfUser ->
        ResetPasswordDialog(
            username = bfUser.username,
            protocolLabel = strings.stSharedHttpHttps,
            minPasswordLength = 6,
            onDismiss = { resettingBabyFeedUser = null },
            onConfirm = { newPass ->
                viewModel.createOrUpdateBabyFeedUser(bfUser.username, newPass, overwrite = true, targetServerId = selectedServerFilter)
                resettingBabyFeedUser = null
            }
        )
    }
}

@Composable
private fun UploadedFileCard(
    file: SiteUploadedFile,
    onDelete: () -> Unit
) {
    val strings = LocalAppStrings.current
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(9.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.InsertDriveFile,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = file.relativeName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "@${file.owner} • ${file.siteName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("delete_uploaded_file_${file.owner}_${file.relativeName}")
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = strings.stDeleteFileDesc,
                        tint = CoralError,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = file.mimeType,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = MaterialTheme.colorScheme.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = Formatters.formatBytes(file.sizeBytes),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Text(
                    text = Formatters.formatTime(file.updated),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun BabyFeedDataCard(
    data: BabyFeedData,
    onInspect: () -> Unit,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit
) {
    val strings = LocalAppStrings.current
    Card(
        onClick = onInspect,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.38f))
    ) {
        Column(
            modifier = Modifier.padding(9.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.DataObject,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "@${data.username} (rev ${data.rev})",
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Surface(
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = "API /api",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        maxLines = 1
                    )
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = MaterialTheme.shapes.small
            ) {
                Text(
                    text = data.json,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(6.dp)
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = String.format(Locale.US, strings.stUpdatedAtFmt, Formatters.formatTime(data.updated)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row {
                    IconButton(
                        onClick = onEdit,
                        modifier = Modifier.testTag("edit_bf_data_${data.username}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = strings.stEditJsonDesc,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = onCopy,
                        modifier = Modifier.testTag("copy_bf_data_${data.username}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = strings.stCopyJsonDesc,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.testTag("delete_bf_data_${data.username}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteOutline,
                            contentDescription = strings.stDeleteDataDesc,
                            tint = CoralError,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BabyFeedAccountCard(
    user: BabyFeedUser,
    hasActiveSession: Boolean,
    onResetPassword: () -> Unit,
    onDelete: () -> Unit
) {
    val strings = LocalAppStrings.current
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(
            1.dp,
            if (hasActiveSession) EmeraldPulse.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier.padding(9.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Person,
                        contentDescription = null,
                        tint = if (hasActiveSession) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Column {
                        Text(
                            text = "@${user.username}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = strings.stSharedHttpHttps,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row {
                    IconButton(
                        onClick = onResetPassword,
                        modifier = Modifier.testTag("reset_bf_user_${user.username}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Key,
                            contentDescription = strings.stResetPassDesc,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.testTag("delete_bf_user_${user.username}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteOutline,
                            contentDescription = strings.stRemoveAccountDesc,
                            tint = CoralError,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = "API /api",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                if (hasActiveSession) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = strings.stActiveSession,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Text(
                    text = String.format(Locale.US, strings.stCreatedAtFmt, Formatters.formatTime(user.created)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun DataRecordCard(
    record: ServerDataRecord,
    serverName: String,
    onInspect: () -> Unit,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit
) {
    val strings = LocalAppStrings.current
    Card(
        onClick = onInspect,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(9.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.DataObject,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "${record.collection}/${record.recordKey}",
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = serverName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = MaterialTheme.shapes.small
            ) {
                Text(
                    text = record.payloadJson,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(6.dp)
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val meta = buildString {
                    if (!record.ownerUsername.isNullOrBlank()) {
                        append("@${record.ownerUsername} • ")
                    }
                    append(Formatters.formatTime(record.updatedAt))
                }
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row {
                    IconButton(
                        onClick = onEdit,
                        modifier = Modifier.testTag("edit_record_${record.recordKey}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = strings.stEditJsonDesc,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = onCopy,
                        modifier = Modifier.testTag("copy_record_${record.recordKey}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = strings.stCopyJsonDesc,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.testTag("delete_record_${record.recordKey}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteOutline,
                            contentDescription = strings.stDeleteRecordDesc,
                            tint = CoralError,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UserAccountCard(
    user: ServerUser,
    serverName: String,
    hasActiveSession: Boolean,
    onResetPassword: () -> Unit,
    onDelete: () -> Unit
) {
    val strings = LocalAppStrings.current
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(
            1.dp,
            if (hasActiveSession) EmeraldPulse.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier.padding(9.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Person,
                        contentDescription = null,
                        tint = if (hasActiveSession) EmeraldPulse else MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Column {
                        Text(
                            text = user.displayName.ifBlank { user.username },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "@${user.username} • $serverName",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row {
                    IconButton(
                        onClick = onResetPassword,
                        modifier = Modifier.testTag("reset_user_${user.username}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Key,
                            contentDescription = strings.stResetPassDesc,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.testTag("delete_user_${user.username}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteOutline,
                            contentDescription = strings.stRemoveAccountDesc,
                            tint = CoralError,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = user.role.uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                if (hasActiveSession) {
                    Surface(
                        color = EmeraldPulse.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.VerifiedUser,
                                contentDescription = null,
                                tint = EmeraldPulse,
                                modifier = Modifier.size(11.dp)
                            )
                            Text(
                                text = strings.stActiveSession,
                                style = MaterialTheme.typography.labelSmall,
                                color = EmeraldPulse
                            )
                        }
                    }
                }
                val lastLogin = user.lastLoginAt?.let {
                    String.format(Locale.US, strings.stLastLoginFmt, Formatters.formatTime(it))
                } ?: strings.stNoLoginYet
                Text(
                    text = lastLogin,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun EmptyStorageNotice(
    title: String,
    subtitle: String
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Storage,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(30.dp)
            )
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun CreateRecordDialog(
    servers: List<ServerInstance>,
    initialServerId: String,
    onDismiss: () -> Unit,
    onSave: (serverId: String, collection: String, key: String?, payloadJson: String) -> Unit
) {
    val strings = LocalAppStrings.current
    var selectedServerId by remember { mutableStateOf(initialServerId) }
    var collection by remember { mutableStateOf("notes") }
    var key by remember { mutableStateOf("") }
    var payload by remember(strings) {
        mutableStateOf(
            JSONObject()
                .put("title", strings.stSampleNoteTitle)
                .put("message", strings.stSampleNoteMessage)
                .toString()
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.stNewRecordTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (servers.size > 1) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        servers.forEach { srv ->
                            FilterChip(
                                selected = selectedServerId == srv.id,
                                onClick = { selectedServerId = srv.id },
                                label = { Text(srv.name, maxLines = 1) }
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = collection,
                    onValueChange = { collection = it },
                    label = { Text(strings.stCollectionLabel) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("dialog_record_collection")
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text(strings.stKeyOptionalLabel) },
                    placeholder = { Text(strings.stKeyAutoHint) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("dialog_record_key")
                )
                OutlinedTextField(
                    value = payload,
                    onValueChange = { payload = it },
                    label = { Text(strings.stJsonDataLabel) },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth().testTag("dialog_record_payload")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(selectedServerId, collection, key.takeIf { it.isNotBlank() }, payload) },
                modifier = Modifier.testTag("dialog_save_record_button")
            ) {
                Text(strings.save)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.cancel)
            }
        }
    )
}

@Composable
private fun CreateUserDialog(
    servers: List<ServerInstance>,
    initialServerId: String,
    onDismiss: () -> Unit,
    onSaveHosted: (serverId: String, username: String, password: String, displayName: String, role: String) -> Unit,
    onSaveBabyFeed: (username: String, password: String) -> Unit
) {
    val strings = LocalAppStrings.current
    var apiMode by remember { mutableIntStateOf(0) } // 0 = /_api (per server), 1 = /api (shared)
    var selectedServerId by remember { mutableStateOf(initialServerId) }
    var username by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var role by remember { mutableStateOf("user") }

    val cleanUser = username.trim().lowercase()
    val isBabyFeedValid = cleanUser.matches(Regex("^[a-z0-9._-]{3,32}$")) && password.length in 6..128
    val isHostedValid = cleanUser.length >= 2 && password.length >= 4

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.stNewUserTitle) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("dialog_user_api_mode")
                ) {
                    val modes = listOf(strings.stModeServerApi, strings.stModeSharedApi)
                    modes.forEachIndexed { idx, label ->
                        SegmentedButton(
                            selected = apiMode == idx,
                            onClick = { apiMode = idx },
                            shape = SegmentedButtonDefaults.itemShape(idx, modes.size)
                        ) {
                            Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (apiMode == 0 && servers.size > 1) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        servers.forEach { srv ->
                            FilterChip(
                                selected = selectedServerId == srv.id,
                                onClick = { selectedServerId = srv.id },
                                label = { Text(srv.name, maxLines = 1) }
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(strings.stUsernameLabel) },
                    placeholder = { Text(if (apiMode == 1) strings.stUsernameHintShared else strings.stUsernameHintHosted) },
                    supportingText = if (apiMode == 1) {
                        { Text(strings.stSharedUsernameRule) }
                    } else null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("dialog_user_username")
                )
                if (apiMode == 0) {
                    OutlinedTextField(
                        value = displayName,
                        onValueChange = { displayName = it },
                        label = { Text(strings.stDisplayNameLabel) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("dialog_user_display")
                    )
                }
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(if (apiMode == 1) strings.stPassMin6Label else strings.stPassMin4Label) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("dialog_user_password")
                )
                if (apiMode == 0) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("user", "admin").forEach { r ->
                            FilterChip(
                                selected = role == r,
                                onClick = { role = r },
                                label = { Text(r.uppercase()) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (apiMode == 1) {
                        onSaveBabyFeed(username, password)
                    } else {
                        onSaveHosted(selectedServerId, username, password, displayName, role)
                    }
                },
                enabled = if (apiMode == 1) isBabyFeedValid else isHostedValid,
                modifier = Modifier.testTag("dialog_save_user_button")
            ) {
                Text(strings.stCreateAccountBtn)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.cancel)
            }
        }
    )
}

@Composable
private fun EditJsonDialog(
    title: String,
    subtitle: String,
    initialJson: String,
    requireJsonObject: Boolean,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    val strings = LocalAppStrings.current
    var jsonText by remember(initialJson) {
        val formatted = runCatching {
            val trimmed = initialJson.trim()
            if (trimmed.startsWith("[")) JSONArray(trimmed).toString(2) else JSONObject(trimmed).toString(2)
        }.getOrElse { initialJson }
        mutableStateOf(formatted)
    }
    var validationError by remember { mutableStateOf<String?>(null) }

    fun validate(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return strings.stJsonErrEmpty
        val isValid = if (requireJsonObject) {
            runCatching { JSONObject(trimmed) }.isSuccess
        } else {
            runCatching { JSONObject(trimmed) }.isSuccess || runCatching { JSONArray(trimmed) }.isSuccess
        }
        return if (isValid) null else if (requireJsonObject) {
            strings.stJsonErrObject
        } else {
            strings.stJsonErrSyntax
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
                OutlinedTextField(
                    value = jsonText,
                    onValueChange = {
                        jsonText = it
                        validationError = validate(it)
                    },
                    label = { Text(strings.stJsonContentLabel) },
                    isError = validationError != null,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    minLines = 6,
                    maxLines = 12,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("dialog_edit_json_input")
                )
                if (validationError != null) {
                    Text(
                        text = validationError!!,
                        style = MaterialTheme.typography.labelSmall,
                        color = CoralError
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = {
                            val trimmed = jsonText.trim()
                            runCatching {
                                if (!requireJsonObject && trimmed.startsWith("[")) {
                                    JSONArray(trimmed).toString(2)
                                } else {
                                    JSONObject(trimmed).toString(2)
                                }
                            }.onSuccess { pretty ->
                                jsonText = pretty
                                validationError = null
                            }.onFailure {
                                validationError = validate(jsonText)
                            }
                        }
                    ) {
                        Text(strings.stFormatJsonBtn)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val err = validate(jsonText)
                    if (err != null) {
                        validationError = err
                    } else {
                        onSave(jsonText.trim())
                    }
                },
                enabled = validationError == null && jsonText.isNotBlank(),
                modifier = Modifier.testTag("dialog_edit_json_save")
            ) {
                Text(strings.save)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.cancel)
            }
        }
    )
}

@Composable
private fun ResetPasswordDialog(
    username: String,
    protocolLabel: String,
    minPasswordLength: Int,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    val strings = LocalAppStrings.current
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    val mismatch = confirmPassword.isNotEmpty() && newPassword != confirmPassword
    val isValid = newPassword.length >= minPasswordLength && newPassword == confirmPassword

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.stResetPassTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "@$username • $protocolLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
                OutlinedTextField(
                    value = newPassword,
                    onValueChange = { newPassword = it },
                    label = { Text(String.format(Locale.US, strings.stNewPassMinFmt, minPasswordLength)) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("dialog_reset_password_input")
                )
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = { confirmPassword = it },
                    label = { Text(strings.stConfirmPassLabel) },
                    visualTransformation = PasswordVisualTransformation(),
                    isError = mismatch,
                    supportingText = if (mismatch) {
                        { Text(strings.stPassMismatchErr) }
                    } else null,
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("dialog_reset_password_confirm")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(newPassword) },
                enabled = isValid,
                modifier = Modifier.testTag("dialog_reset_password_save")
            ) {
                Text(strings.stUpdateBtn)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.cancel)
            }
        }
    )
}
