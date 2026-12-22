package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.FolderSourceType
import com.example.data.model.SslMode
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanTelemetry
import com.example.ui.theme.EmeraldPulse
import com.example.ui.viewmodel.MainViewModel
import com.example.ui.viewmodel.EditorUiState
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ServerEditorScreen(
    viewModel: MainViewModel,
    isWideLayout: Boolean = false,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    val state by viewModel.editorState.collectAsStateWithLifecycle()

    BackHandler(onBack = onNavigateBack)

    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        uri?.let { viewModel.onFolderPickedFromSaf(it) }
    }

    val p12Picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let { viewModel.importPkcs12InEditor(it) }
    }

    val pemCertPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let { viewModel.setPemCertUri(it) }
    }

    val pemKeyPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let { viewModel.setPemKeyUri(it) }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Text(
                        text = if (state.isEditing) strings.edTitleEdit else strings.edTitleNew,
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.testTag("editor_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = strings.edBackDesc
                        )
                    }
                },
                actions = {
                    Button(
                        onClick = { viewModel.saveEditorServer(onSaved = onNavigateBack) },
                        enabled = !state.isBusy,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .testTag("save_server_button")
                    ) {
                        if (state.isBusy) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(strings.edSaveBtn)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .let {
                    if (!isWideLayout) {
                        it.windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                    } else {
                        it
                    }
                }
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = if (isWideLayout) Modifier.fillMaxWidth() else Modifier.widthIn(max = 620.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                state.errorMessage?.let { err ->
                    Surface(
                        color = CoralError.copy(alpha = 0.14f),
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, CoralError.copy(alpha = 0.4f))
                    ) {
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = CoralError,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp)
                        )
                    }
                }

                state.statusMessage?.let { msg ->
                    Surface(
                        color = EmeraldPulse.copy(alpha = 0.14f),
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, EmeraldPulse.copy(alpha = 0.4f))
                    ) {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = EmeraldPulse,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp)
                        )
                    }
                }

                if (isWideLayout) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            IdentityAndFolderSection(
                                state = state,
                                viewModel = viewModel,
                                onPickFolder = { folderPicker.launch(null) }
                            )
                            ServingOptionsSection(
                                state = state,
                                viewModel = viewModel
                            )
                            SecurityOptionsSection(
                                state = state,
                                viewModel = viewModel
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            NetworkAndHostsSection(
                                state = state,
                                viewModel = viewModel
                            )
                            SslConfigurationSection(
                                state = state,
                                viewModel = viewModel,
                                onPickPkcs12 = {
                                    p12Picker.launch(arrayOf("application/x-pkcs12", "application/octet-stream", "*/*"))
                                },
                                onPickPemCert = { pemCertPicker.launch(arrayOf("*/*")) },
                                onPickPemKey = { pemKeyPicker.launch(arrayOf("*/*")) }
                            )
                        }
                    }
                } else {
                    IdentityAndFolderSection(
                        state = state,
                        viewModel = viewModel,
                        onPickFolder = { folderPicker.launch(null) }
                    )
                    NetworkAndHostsSection(
                        state = state,
                        viewModel = viewModel
                    )
                    SslConfigurationSection(
                        state = state,
                        viewModel = viewModel,
                        onPickPkcs12 = {
                            p12Picker.launch(arrayOf("application/x-pkcs12", "application/octet-stream", "*/*"))
                        },
                        onPickPemCert = { pemCertPicker.launch(arrayOf("*/*")) },
                        onPickPemKey = { pemKeyPicker.launch(arrayOf("*/*")) }
                    )
                    ServingOptionsSection(
                        state = state,
                        viewModel = viewModel
                    )
                    SecurityOptionsSection(
                        state = state,
                        viewModel = viewModel
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))
            }
        }
    }
}

@Composable
private fun IdentityAndFolderSection(
    state: EditorUiState,
    viewModel: MainViewModel,
    onPickFolder: () -> Unit
) {
    val strings = LocalAppStrings.current
    EditorSectionCard(title = strings.edIdentityFolderTitle) {
        OutlinedTextField(
            value = state.name,
            onValueChange = viewModel::updateEditorName,
            label = { Text(strings.edInstanceNameLabel) },
            placeholder = { Text(strings.edInstanceNameHint) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("editor_name_input")
        )

        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = MaterialTheme.shapes.small,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = if (state.folderDisplayName.isBlank()) {
                        strings.edNoFolderSelected
                    } else {
                        state.folderDisplayName
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = if (state.folderDisplayName.isBlank()) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        CyanTelemetry
                    }
                )
                if (state.folderUri.isNotBlank()) {
                    Text(
                        text = if (state.folderSourceType == FolderSourceType.SAF_TREE) {
                            "Storage Access Framework (SAF)"
                        } else {
                            state.folderUri
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (state.folderUri.isNotBlank() && state.folderWritePermissionMissing) {
            Surface(
                color = AmberWarn.copy(alpha = 0.14f),
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, AmberWarn.copy(alpha = 0.45f))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint = AmberWarn,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = strings.folderWritePermWarning,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    OutlinedButton(
                        onClick = onPickFolder,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("editor_regrant_folder_button")
                    ) {
                        Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(strings.folderRegrantBtn, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        Button(
            onClick = onPickFolder,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .testTag("pick_folder_button")
        ) {
            Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(strings.edPickFolderBtn)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NetworkAndHostsSection(
    state: EditorUiState,
    viewModel: MainViewModel
) {
    val strings = LocalAppStrings.current
    EditorSectionCard(title = strings.edPortHostsTitle) {
        OutlinedTextField(
            value = state.portText,
            onValueChange = viewModel::updateEditorPort,
            label = { Text(strings.edPortLabel) },
            placeholder = { Text(strings.edPortPlaceholder) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            supportingText = {
                Text(strings.edPortHint)
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("editor_port_input")
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            SuggestionChip(
                onClick = { viewModel.updateEditorPort("8080") },
                label = { Text("8080 (HTTP)", style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("port_preset_8080")
            )
            SuggestionChip(
                onClick = { viewModel.updateEditorPort("8443") },
                label = { Text("8443 (HTTPS)", style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("port_preset_8443")
            )
            SuggestionChip(
                onClick = { viewModel.updateEditorPort("") },
                label = { Text(strings.edPortNoneChip, style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("port_preset_none")
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = state.hostInput,
                onValueChange = viewModel::updateEditorHostInput,
                label = { Text(strings.edNewHostLabel) },
                placeholder = { Text("web.local") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { viewModel.addEditorHost() }),
                modifier = Modifier
                    .weight(1f)
                    .testTag("editor_host_input")
            )
            Button(
                onClick = { viewModel.addEditorHost() },
                contentPadding = PaddingValues(horizontal = 12.dp),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("add_host_button")
            ) {
                Icon(Icons.Filled.Add, contentDescription = strings.edAddHostDesc)
            }
        }

        // Active host chips
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            state.hostnames.forEach { host ->
                InputChip(
                    selected = true,
                    onClick = { viewModel.removeEditorHost(host) },
                    label = {
                        Text(
                            text = host,
                            style = MaterialTheme.typography.labelSmall
                        )
                    },
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = String.format(Locale.US, strings.edRemoveHostDescFmt, host),
                            modifier = Modifier.size(14.dp)
                        )
                    }
                )
            }
        }

        Text(
            text = strings.edQuickSuggestions,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf("web.local", "www.web.local", "api.web.local", "assets.local")
                .filter { it !in state.hostnames }
                .forEach { suggestion ->
                    SuggestionChip(
                        onClick = { viewModel.addEditorHost(suggestion) },
                        label = {
                            Text("+ $suggestion", style = MaterialTheme.typography.labelSmall)
                        }
                    )
                }
        }
    }
}

@Composable
private fun SslConfigurationSection(
    state: EditorUiState,
    viewModel: MainViewModel,
    onPickPkcs12: () -> Unit,
    onPickPemCert: () -> Unit,
    onPickPemKey: () -> Unit
) {
    val strings = LocalAppStrings.current
    EditorSectionCard(title = strings.edSslTitle) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = strings.edEnableHttpsTitle,
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    text = strings.edEnableHttpsSub,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = state.sslEnabled,
                onCheckedChange = viewModel::updateEditorSslEnabled,
                modifier = Modifier.testTag("ssl_enable_switch")
            )
        }

        if (state.sslEnabled) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                val modes = listOf(
                    SslMode.SELF_SIGNED to "Auto-SAN",
                    SslMode.CUSTOM_PKCS12 to "PKCS#12",
                    SslMode.CUSTOM_PEM to "PEM"
                )
                modes.forEachIndexed { index, (mode, label) ->
                    SegmentedButton(
                        selected = state.sslMode == mode,
                        onClick = { viewModel.updateEditorSslMode(mode) },
                        shape = SegmentedButtonDefaults.itemShape(index, modes.size)
                    ) {
                        Text(label, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            when (state.sslMode) {
                SslMode.SELF_SIGNED, SslMode.NONE -> {
                    Surface(
                        color = EmeraldPulse.copy(alpha = 0.1f),
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(1.dp, EmeraldPulse.copy(alpha = 0.3f))
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Lock,
                                contentDescription = null,
                                tint = EmeraldPulse,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = String.format(Locale.US, strings.edAutoSanBannerFmt, state.hostnames.joinToString(", ")),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }

                SslMode.CUSTOM_PKCS12 -> {
                    OutlinedTextField(
                        value = state.sslKeystorePassword,
                        onValueChange = viewModel::updateEditorKeystorePassword,
                        label = { Text(strings.edPkcs12PassLabel) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = onPickPkcs12,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(strings.edSelectP12Btn)
                    }
                }

                SslMode.CUSTOM_PEM -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onPickPemCert,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = state.pemCertName.ifBlank { strings.edCertFileDefault },
                                maxLines = 1
                            )
                        }
                        OutlinedButton(
                            onClick = onPickPemKey,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.Key, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = state.pemKeyName.ifBlank { strings.edKeyFileDefault },
                                maxLines = 1
                            )
                        }
                    }
                    Button(
                        onClick = { viewModel.importPemPairInEditor() },
                        enabled = state.pemCertUri != null && state.pemKeyUri != null,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(strings.edImportPemBtn)
                    }
                }

                SslMode.LETS_ENCRYPT -> {
                    Surface(
                        color = EmeraldPulse.copy(alpha = 0.1f),
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(1.dp, EmeraldPulse.copy(alpha = 0.3f))
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Lock,
                                contentDescription = null,
                                tint = EmeraldPulse,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = strings.edLetsEncryptNotice,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }

            if (!state.sslSubjectCn.isNullOrBlank()) {
                Text(
                    text = String.format(Locale.US, strings.edActiveCnFmt, state.sslSubjectCn),
                    style = MaterialTheme.typography.labelSmall,
                    color = CyanTelemetry
                )
            }
        }
    }
}

@Composable
private fun ServingOptionsSection(
    state: EditorUiState,
    viewModel: MainViewModel
) {
    val strings = LocalAppStrings.current
    EditorSectionCard(title = strings.edOptionsTitle) {
        OptionToggleRow(
            title = strings.edOptAutoIndex,
            subtitle = strings.edOptAutoIndexSub,
            checked = state.autoIndex,
            onCheckedChange = { viewModel.updateEditorOptions(autoIndex = it) }
        )
        OptionToggleRow(
            title = strings.edOptPython,
            subtitle = strings.edOptPythonSub,
            checked = state.pythonEnabled,
            onCheckedChange = { viewModel.updateEditorOptions(pythonEnabled = it) }
        )
        OptionToggleRow(
            title = strings.edOptDirListing,
            subtitle = strings.edOptDirListingSub,
            checked = state.directoryListing,
            onCheckedChange = { viewModel.updateEditorOptions(directoryListing = it) }
        )
        OptionToggleRow(
            title = strings.edOptCors,
            subtitle = strings.edOptCorsSub,
            checked = state.corsEnabled,
            onCheckedChange = { viewModel.updateEditorOptions(corsEnabled = it) }
        )
        OptionToggleRow(
            title = strings.edOptMdns,
            subtitle = strings.edOptMdnsSub,
            checked = state.mdnsEnabled,
            onCheckedChange = { viewModel.updateEditorOptions(mdnsEnabled = it) }
        )
        OptionToggleRow(
            title = strings.edOptBabyFeedApi,
            subtitle = strings.edOptBabyFeedApiSub,
            checked = state.babyFeedApiEnabled,
            onCheckedChange = { viewModel.updateEditorOptions(babyFeedApiEnabled = it) }
        )
        OptionToggleRow(
            title = strings.edOptBackendApi,
            subtitle = strings.edOptBackendApiSub,
            checked = state.backendApiEnabled,
            onCheckedChange = { viewModel.updateEditorOptions(backendApiEnabled = it) }
        )
        OptionToggleRow(
            title = strings.edOptSpa,
            subtitle = strings.edOptSpaSub,
            checked = state.spaFallback,
            onCheckedChange = { viewModel.updateEditorOptions(spaFallback = it) }
        )
        if (!state.sslEnabled) {
            OptionToggleRow(
                title = strings.edOptRedirectHttps,
                subtitle = strings.edOptRedirectHttpsSub,
                checked = state.httpRedirectHttps,
                onCheckedChange = { viewModel.updateEditorOptions(httpRedirectHttps = it) }
            )
        }
        OptionToggleRow(
            title = strings.edOptBoot,
            subtitle = strings.edOptBootSub,
            checked = state.autoStartOnBoot,
            onCheckedChange = { viewModel.updateEditorOptions(autoStartOnBoot = it) }
        )
        OptionToggleRow(
            title = strings.edOptStartOnSave,
            subtitle = strings.edOptStartOnSaveSub,
            checked = state.isEnabledOnSave,
            onCheckedChange = { viewModel.updateEditorOptions(isEnabledOnSave = it) }
        )
    }
}

@Composable
private fun SecurityOptionsSection(
    state: EditorUiState,
    viewModel: MainViewModel
) {
    val strings = LocalAppStrings.current
    EditorSectionCard(title = strings.edSecurityTitle) {
        OptionToggleRow(
            title = strings.edOptRequireAuthData,
            subtitle = strings.edOptRequireAuthDataSub,
            checked = state.requireAuthForDataApi,
            onCheckedChange = { viewModel.updateEditorOptions(requireAuthForDataApi = it) }
        )

        if (state.corsEnabled) {
            OutlinedTextField(
                value = state.corsAllowedOriginsText,
                onValueChange = { viewModel.updateEditorSecurityFields(corsAllowedOriginsText = it) },
                label = { Text(strings.edCorsOriginsLabel) },
                supportingText = { Text(strings.edCorsOriginsHint) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        OutlinedTextField(
            value = state.basicAuthUsername,
            onValueChange = { viewModel.updateEditorSecurityFields(basicAuthUsername = it) },
            label = { Text(strings.edBasicAuthUserLabel) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = state.basicAuthPasswordInput,
            onValueChange = { viewModel.updateEditorSecurityFields(basicAuthPasswordInput = it) },
            label = { Text(strings.edBasicAuthPassLabel) },
            supportingText = if (state.existingBasicAuthHash.isNotBlank()) {
                { Text(strings.edBasicAuthPassConfiguredHint) }
            } else null,
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        if (state.basicAuthUsername.isNotBlank() || state.existingBasicAuthHash.isNotBlank()) {
            OutlinedButton(
                onClick = viewModel::clearEditorBasicAuth,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text(strings.edBasicAuthClearBtn)
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        OutlinedTextField(
            value = state.allowedClientIpsText,
            onValueChange = { viewModel.updateEditorSecurityFields(allowedClientIpsText = it) },
            label = { Text(strings.edAllowedIpsLabel) },
            supportingText = { Text(strings.edAllowedIpsHint) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun EditorSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            content()
        }
    }
}

@Composable
private fun OptionToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
