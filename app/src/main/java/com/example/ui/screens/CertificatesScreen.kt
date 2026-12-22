package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PhoneIphone
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.CertificateMetadata
import com.example.data.model.ServerInstance
import com.example.data.model.SslMode
import com.example.ui.components.Formatters
import com.example.ui.components.HostChip
import com.example.ui.components.QrCodeDialog
import com.example.ui.components.QrTargetOption
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.example.data.settings.UiDensity
import com.example.security.AcmeDuckDnsManager
import com.example.security.AcmePublicCertState
import com.example.server.MdnsStatus
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.EmeraldPulse
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.LocalUiDensity
import com.example.ui.viewmodel.MainViewModel
import java.util.Locale

@Composable
fun CertificatesScreen(
    viewModel: MainViewModel,
    isWideLayout: Boolean,
    onEditServer: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val strings = LocalAppStrings.current
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val activeIds by viewModel.activeServerIds.collectAsStateWithLifecycle()
    val certMap by viewModel.certMetadataMap.collectAsStateWithLifecycle()
    val localCaMeta by viewModel.localCaMetadata.collectAsStateWithLifecycle()
    val localIps by viewModel.localIpAddresses.collectAsStateWithLifecycle()
    val mdnsStatus by viewModel.mdnsStatus.collectAsStateWithLifecycle()
    val acmeState by viewModel.acmePublicCertState.collectAsStateWithLifecycle()
    val initialDuckToken = remember { viewModel.getDuckDnsToken() }

    val activeHttpServer = remember(servers, activeIds) {
        servers.firstOrNull { !it.sslEnabled && it.id in activeIds }
            ?: servers.firstOrNull { !it.sslEnabled && it.isEnabled }
    }
    val stoppedHttpServer = remember(servers, activeIds) {
        servers.firstOrNull { !it.sslEnabled && it.id !in activeIds && !it.isEnabled }
    }
    val activeHttpsServer = remember(servers, activeIds) {
        servers.firstOrNull { it.sslEnabled && it.id in activeIds }
            ?: servers.firstOrNull { it.sslEnabled && it.isEnabled }
    }
    val caEndpointServer = activeHttpServer ?: activeHttpsServer
    val caScheme = caEndpointServer?.scheme ?: "http"
    val caPort = caEndpointServer?.port ?: 8080
    val suggestedHost = remember(caEndpointServer, localIps) {
        caEndpointServer?.hostnames?.firstOrNull()
            ?: localIps.firstOrNull()
            ?: "localhost"
    }
    val primaryIp = localIps.firstOrNull()

    fun copyCaUrl(url: String) {
        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cb.setPrimaryClip(ClipData.newPlainText("CA URL", url))
        Toast.makeText(context, String.format(Locale.US, strings.copiedFormat, url), Toast.LENGTH_SHORT).show()
    }

    fun openCaUrl(url: String) {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }.onFailure {
            copyCaUrl(url)
        }
    }

    fun shareLocalCaCertificate() {
        val file = viewModel.exportLocalCaFile()
        if (file == null) {
            Toast.makeText(context, strings.certCaShareUnavailable, Toast.LENGTH_SHORT).show()
        } else {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "application/x-x509-ca-cert"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(share, strings.certCaShareChooser))
        }
    }

    var importTargetServer by remember { mutableStateOf<ServerInstance?>(null) }
    var p12Password by remember { mutableStateOf("") }
    var showCaQrDialog by remember { mutableStateOf(false) }

    val p12Picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val srv = importTargetServer
        if (uri != null && srv != null) {
            viewModel.importPkcs12ForExistingServer(srv, uri, p12Password)
            importTargetServer = null
            p12Password = ""
        }
    }

    val density = LocalUiDensity.current
    val hPad = if (density == UiDensity.COMPACT) 8.dp else 10.dp

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = hPad)
    ) {
        Spacer(modifier = Modifier.height(if (density == UiDensity.COMPACT) 4.dp else 6.dp))
        Text(
            text = strings.certTitle,
            style = MaterialTheme.typography.headlineMedium
        )
        Text(
            text = strings.certSubtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(6.dp))

        if (servers.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                LocalCaTrustCard(
                    caMetadata = localCaMeta,
                    suggestedHost = suggestedHost,
                    primaryIp = primaryIp,
                    caScheme = caScheme,
                    caPort = caPort,
                    hasActiveHttp = activeHttpServer != null,
                    hasStoppedHttp = stoppedHttpServer != null,
                    stoppedHttpPort = stoppedHttpServer?.port,
                    hasAnyActiveEndpoint = caEndpointServer != null,
                    mdnsStatus = mdnsStatus,
                    isWideLayout = isWideLayout,
                    onActivateHttp = {
                        if (stoppedHttpServer != null) {
                            viewModel.toggleServer(stoppedHttpServer, true)
                        } else {
                            viewModel.ensureHttpCaCompanionServer()
                        }
                    },
                    onCopyCaUrl = ::copyCaUrl,
                    onOpenCaUrl = ::openCaUrl,
                    onShareCa = ::shareLocalCaCertificate,
                    onShowQr = { showCaQrDialog = true }
                )
                PublicCertDuckDnsCard(
                    acmeState = acmeState,
                    initialToken = initialDuckToken,
                    httpsServers = servers.filter { it.sslEnabled && it.sslMode != SslMode.NONE },
                    defaultTargetId = viewModel.resolveDefaultPublicCertServerId(servers),
                    activeIds = activeIds,
                    isWideLayout = isWideLayout,
                    onOpenTosUrl = { openCaUrl(AcmeDuckDnsManager.LETS_ENCRYPT_TOS_URL) },
                    onCopyPublicUrl = ::copyCaUrl,
                    onOpenPublicUrl = ::openCaUrl,
                    onToggleAutoRenew = viewModel::setDuckDnsAutoRenewEnabled,
                    onSaveConfig = viewModel::saveDuckDnsConfiguration,
                    onRequestCertNow = viewModel::requestPublicCertificateNow
                )
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = MaterialTheme.shapes.large,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.VerifiedUser,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(34.dp)
                        )
                        Text(
                            text = strings.certNoInstancesTitle,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = strings.certNoInstancesSub,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(if (isWideLayout) 2 else 1),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = 14.dp)
            ) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    LocalCaTrustCard(
                        caMetadata = localCaMeta,
                        suggestedHost = suggestedHost,
                        primaryIp = primaryIp,
                        caScheme = caScheme,
                        caPort = caPort,
                        hasActiveHttp = activeHttpServer != null,
                        hasStoppedHttp = stoppedHttpServer != null,
                        stoppedHttpPort = stoppedHttpServer?.port,
                        hasAnyActiveEndpoint = caEndpointServer != null,
                        mdnsStatus = mdnsStatus,
                        isWideLayout = isWideLayout,
                        onActivateHttp = {
                            if (stoppedHttpServer != null) {
                                viewModel.toggleServer(stoppedHttpServer, true)
                            } else {
                                viewModel.ensureHttpCaCompanionServer()
                            }
                        },
                        onCopyCaUrl = ::copyCaUrl,
                        onOpenCaUrl = ::openCaUrl,
                        onShareCa = ::shareLocalCaCertificate,
                        onShowQr = { showCaQrDialog = true }
                    )
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    PublicCertDuckDnsCard(
                        acmeState = acmeState,
                        initialToken = initialDuckToken,
                        httpsServers = servers.filter { it.sslEnabled && it.sslMode != SslMode.NONE },
                        defaultTargetId = viewModel.resolveDefaultPublicCertServerId(servers),
                        activeIds = activeIds,
                        isWideLayout = isWideLayout,
                        onOpenTosUrl = { openCaUrl(AcmeDuckDnsManager.LETS_ENCRYPT_TOS_URL) },
                        onCopyPublicUrl = ::copyCaUrl,
                        onOpenPublicUrl = ::openCaUrl,
                        onToggleAutoRenew = viewModel::setDuckDnsAutoRenewEnabled,
                        onSaveConfig = viewModel::saveDuckDnsConfiguration,
                        onRequestCertNow = viewModel::requestPublicCertificateNow
                    )
                }
                items(servers, key = { it.id }) { server ->
                    CertificateServerCard(
                        server = server,
                        metadata = certMap[server.id],
                        onRegenerate = { viewModel.regenerateCertificate(server) },
                        onImportP12 = {
                            p12Password = ""
                            importTargetServer = server
                        },
                        onExportCrt = {
                            val file = viewModel.exportCertificateFile(server)
                            if (file == null) {
                                Toast.makeText(context, strings.certServerExportUnavailable, Toast.LENGTH_SHORT).show()
                            } else {
                                val uri = FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    file
                                )
                                val share = Intent(Intent.ACTION_SEND).apply {
                                    type = "application/x-x509-ca-cert"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(share, strings.certServerExportChooser))
                            }
                        },
                        onConfigure = { onEditServer(server.id) }
                    )
                }
            }
        }
    }

    importTargetServer?.let { srv ->
        AlertDialog(
            onDismissRequest = { importTargetServer = null },
            title = { Text(String.format(Locale.US, strings.certImportP12TitleFmt, srv.name)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = strings.certImportP12Desc,
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = p12Password,
                        onValueChange = { p12Password = it },
                        label = { Text(strings.certPassLabel) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    p12Picker.launch(arrayOf("application/x-pkcs12", "application/octet-stream", "*/*"))
                }) {
                    Text(strings.certChooseP12Btn)
                }
            },
            dismissButton = {
                TextButton(onClick = { importTargetServer = null }) {
                    Text(strings.cancel)
                }
            }
        )
    }

    if (showCaQrDialog) {
        val isStd = (caScheme == "http" && caPort == 80) || (caScheme == "https" && caPort == 443)
        val portPart = if (isStd) "" else ":$caPort"
        val qrOptions = buildList {
            primaryIp?.let { ip ->
                add(QrTargetOption("Wi-Fi IP ($ip)", "$caScheme://$ip$portPart/ca.crt"))
            }
            if (suggestedHost != primaryIp) {
                add(QrTargetOption(suggestedHost, "$caScheme://$suggestedHost$portPart/ca.crt"))
            }
        }
        QrCodeDialog(
            title = strings.certQrCaTitle,
            subtitle = if (activeHttpServer != null) {
                strings.certQrCaSubtitleActive
            } else {
                strings.certQrCaSubtitleNoHttp
            },
            options = qrOptions,
            onCopyUrl = ::copyCaUrl,
            onDismiss = { showCaQrDialog = false }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CertificateServerCard(
    server: ServerInstance,
    metadata: CertificateMetadata?,
    onRegenerate: () -> Unit,
    onImportP12: () -> Unit,
    onExportCrt: () -> Unit,
    onConfigure: () -> Unit
) {
    val strings = LocalAppStrings.current
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(
            1.dp,
            if (server.sslEnabled) MaterialTheme.colorScheme.secondary.copy(alpha = 0.4f) else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier.padding(9.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = server.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = String.format(Locale.US, strings.srvPortPrefixFmt, server.port, server.hostnames.joinToString(", ")),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Surface(
                    color = if (server.sslEnabled) EmeraldPulse.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = if (server.sslEnabled) Icons.Filled.Lock else Icons.Filled.LockOpen,
                            contentDescription = null,
                            tint = if (server.sslEnabled) EmeraldPulse else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = when {
                                !server.sslEnabled -> "HTTP"
                                server.sslMode == SslMode.SELF_SIGNED -> "Auto-SAN"
                                server.sslMode == SslMode.CUSTOM_PKCS12 -> "PKCS#12"
                                server.sslMode == SslMode.CUSTOM_PEM -> "PEM"
                                server.sslMode == SslMode.LETS_ENCRYPT -> "Let's Encrypt"
                                else -> "TLS"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (server.sslEnabled) EmeraldPulse else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (!server.sslEnabled || metadata == null) {
                Text(
                    text = strings.certNoSslDesc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onRegenerate,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.certActivateAutoSsl)
                    }
                    OutlinedButton(
                        onClick = onConfigure,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(strings.certConfigure)
                    }
                }
            } else {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                CertMetaRow(strings.certSubjectCn, metadata.subjectCn)
                CertMetaRow(strings.certIssuer, metadata.issuerCn)
                CertMetaRow(strings.certValidity, "${Formatters.formatDate(metadata.validFrom)} → ${Formatters.formatDate(metadata.validUntil)}")
                CertMetaRow(strings.certAlgorithm, metadata.algorithm)

                if (metadata.sanDnsNames.isNotEmpty()) {
                    Text(
                        text = "SAN DNS:",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        metadata.sanDnsNames.forEach { dns ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = dns,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }

                Text(
                    text = "SHA-256: ${metadata.sha256Fingerprint.take(35)}...",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = onExportCrt,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(3.dp))
                        Text(".CRT", maxLines = 1, style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(
                        onClick = onRegenerate,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.Autorenew, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(3.dp))
                        Text(strings.certRenew, maxLines = 1, style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(
                        onClick = onImportP12,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(3.dp))
                        Text(".P12", maxLines = 1, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun CertMetaRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocalCaTrustCard(
    caMetadata: CertificateMetadata?,
    suggestedHost: String,
    primaryIp: String?,
    caScheme: String,
    caPort: Int,
    hasActiveHttp: Boolean,
    hasStoppedHttp: Boolean,
    stoppedHttpPort: Int?,
    hasAnyActiveEndpoint: Boolean,
    mdnsStatus: MdnsStatus,
    isWideLayout: Boolean,
    onActivateHttp: () -> Unit,
    onCopyCaUrl: (String) -> Unit,
    onOpenCaUrl: (String) -> Unit,
    onShareCa: () -> Unit,
    onShowQr: () -> Unit
) {
    val strings = LocalAppStrings.current
    val isHttps = caScheme == "https"
    val isStandardPort = (caScheme == "http" && caPort == 80) || (caScheme == "https" && caPort == 443)
    val portSuffix = if (isStandardPort) "" else ":$caPort"
    val hostCaUrl = "$caScheme://$suggestedHost$portSuffix/ca.crt"
    val ipCaUrl = primaryIp?.let { ip -> "$caScheme://$ip$portSuffix/ca.crt" }
    val preferredSafariUrl = ipCaUrl ?: hostCaUrl

    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
                            MaterialTheme.colorScheme.secondary.copy(alpha = 0.05f),
                            Color.Transparent
                        )
                    )
                )
        ) {
            @Composable
            fun CaSummaryColumn(modifier: Modifier = Modifier) {
                Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.VerifiedUser,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Column {
                            Text(
                                text = strings.certCaTitle,
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = strings.certCaSubtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    caMetadata?.let { meta ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        CertMetaRow(strings.certCaIssuer, meta.subjectCn)
                        CertMetaRow(strings.certCaValidity, "${Formatters.formatDate(meta.validFrom)} → ${Formatters.formatDate(meta.validUntil)}")
                        Text(
                            text = "SHA-256: ${meta.sha256Fingerprint.take(35)}...",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (!hasActiveHttp) {
                        Surface(
                            color = AmberWarn.copy(alpha = 0.12f),
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(1.dp, AmberWarn.copy(alpha = 0.45f))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (hasStoppedHttp) {
                                            String.format(Locale.US, strings.certHttpStoppedFmt, stoppedHttpPort ?: 8080)
                                        } else {
                                            strings.certNoHttpCa
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = AmberWarn
                                    )
                                    Text(
                                        text = strings.certHttpCaDesc,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                OutlinedButton(
                                    onClick = onActivateHttp,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    modifier = Modifier.testTag("activate_http_ca_button")
                                ) {
                                    Text(
                                        text = if (hasStoppedHttp) strings.certStartHttp else strings.certActivate8080,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onShareCa,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("share_local_ca_button")
                        ) {
                            Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(strings.certShareCa, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = onShowQr,
                            enabled = hasAnyActiveEndpoint,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier.testTag("qr_local_ca_button")
                        ) {
                            Icon(Icons.Filled.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(strings.certQrCode, maxLines = 1)
                        }
                    }
                }
            }

            @Composable
            fun CaGuideColumn(modifier: Modifier = Modifier) {
                Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (hasAnyActiveEndpoint) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            if (ipCaUrl != null && primaryIp != suggestedHost) {
                                HostChip(
                                    host = primaryIp,
                                    isHttps = isHttps,
                                    port = caPort,
                                    path = "/ca.crt",
                                    badge = "Safari / Wi-Fi",
                                    accent = MaterialTheme.colorScheme.secondary,
                                    onCopy = { onCopyCaUrl(ipCaUrl) },
                                    onOpen = { onOpenCaUrl(ipCaUrl) }
                                )
                            }
                            HostChip(
                                host = suggestedHost,
                                isHttps = isHttps,
                                port = caPort,
                                path = "/ca.crt",
                                badge = if (suggestedHost.endsWith(".local")) "mDNS" else null,
                                onCopy = { onCopyCaUrl(hostCaUrl) },
                                onOpen = { onOpenCaUrl(hostCaUrl) }
                            )
                        }
                    }

                    if (mdnsStatus.errorMessage != null) {
                        Text(
                            text = String.format(Locale.US, strings.certMdnsNoteFmt, mdnsStatus.errorMessage, preferredSafariUrl),
                            style = MaterialTheme.typography.labelSmall,
                            color = AmberWarn
                        )
                    }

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
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PhoneIphone,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = strings.certIosGuideTitle,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                            Text(
                                text = if (hasAnyActiveEndpoint) {
                                    String.format(Locale.US, strings.certIosGuideWithEndpointFmt, preferredSafariUrl)
                                } else {
                                    strings.certIosGuideNoEndpoint
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }

            if (isWideLayout) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    CaSummaryColumn(modifier = Modifier.weight(1.05f))
                    CaGuideColumn(modifier = Modifier.weight(0.95f))
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(9.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CaSummaryColumn(modifier = Modifier.fillMaxWidth())
                    CaGuideColumn(modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PublicCertDuckDnsCard(
    acmeState: AcmePublicCertState,
    initialToken: String,
    httpsServers: List<ServerInstance>,
    defaultTargetId: String?,
    activeIds: Set<String>,
    isWideLayout: Boolean,
    onOpenTosUrl: () -> Unit,
    onCopyPublicUrl: (String) -> Unit,
    onOpenPublicUrl: (String) -> Unit,
    onToggleAutoRenew: (Boolean) -> Unit,
    onSaveConfig: (rawSubdomain: String, token: String, tosAccepted: Boolean, targetServerId: String?, autoRenewEnabled: Boolean) -> Unit,
    onRequestCertNow: (rawSubdomain: String, token: String, tosAccepted: Boolean, targetServerId: String?, autoRenewEnabled: Boolean) -> Unit
) {
    val strings = LocalAppStrings.current
    var domainInput by remember { mutableStateOf(acmeState.subdomain) }
    var tokenInput by remember { mutableStateOf(initialToken) }
    var showToken by remember { mutableStateOf(false) }
    var tosChecked by remember { mutableStateOf(acmeState.tosAccepted) }
    var autoRenewChecked by remember { mutableStateOf(acmeState.autoRenewEnabled) }
    var selectedServerId by remember(acmeState.targetServerId, defaultTargetId, httpsServers) {
        val currentId = acmeState.targetServerId?.takeIf { id -> httpsServers.any { it.id == id } }
        mutableStateOf(currentId ?: defaultTargetId ?: httpsServers.firstOrNull()?.id)
    }

    LaunchedEffect(acmeState.subdomain, acmeState.tosAccepted, acmeState.autoRenewEnabled) {
        if (domainInput.isBlank() && acmeState.subdomain.isNotBlank()) {
            domainInput = acmeState.subdomain
        }
        if (acmeState.tosAccepted) {
            tosChecked = true
        }
        autoRenewChecked = acmeState.autoRenewEnabled
    }

    val normalizedPreview = remember(domainInput) {
        AcmeDuckDnsManager.normalizeDuckDnsDomain(domainInput)
    }
    val domainValid = normalizedPreview.isNotBlank() && AcmeDuckDnsManager.isValidDuckDnsSubdomain(normalizedPreview)
    val selectedServer = remember(httpsServers, selectedServerId) {
        httpsServers.firstOrNull { it.id == selectedServerId } ?: httpsServers.firstOrNull()
    }
    val isCertActive = remember(acmeState, selectedServer, activeIds) {
        acmeState.hasValidCert() &&
            selectedServer != null &&
            selectedServer.id in activeIds &&
            selectedServer.sslMode == SslMode.LETS_ENCRYPT
    }
    val publicUrl = remember(acmeState.fullDomain, selectedServer) {
        if (acmeState.fullDomain.isNotBlank() && selectedServer != null) {
            val portPart = if (selectedServer.port == 443) "" else ":${selectedServer.port}"
            "https://${acmeState.fullDomain}$portPart/"
        } else null
    }

    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(
            1.dp,
            if (acmeState.hasValidCert()) EmeraldPulse.copy(alpha = 0.45f)
            else MaterialTheme.colorScheme.secondary.copy(alpha = 0.4f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Public,
                    contentDescription = null,
                    tint = if (acmeState.hasValidCert()) EmeraldPulse else MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(20.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = strings.certPublicTitle,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = strings.certPublicSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (isWideLayout) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = domainInput,
                        onValueChange = { domainInput = it },
                        label = { Text(strings.certDuckNameLabel) },
                        placeholder = { Text("babycare-silva") },
                        supportingText = {
                            Text(
                                text = when {
                                    domainInput.isBlank() -> strings.certDuckNameHint
                                    domainValid -> "$normalizedPreview.duckdns.org"
                                    else -> strings.certDuckNameInvalid
                                },
                                color = if (domainInput.isNotBlank() && !domainValid) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        isError = domainInput.isNotBlank() && !domainValid,
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("duckdns_domain_input")
                    )
                    OutlinedTextField(
                        value = tokenInput,
                        onValueChange = { tokenInput = it },
                        label = { Text(strings.certDuckTokenLabel) },
                        placeholder = { Text(strings.certDuckTokenPlaceholder) },
                        visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(
                                onClick = { showToken = !showToken },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(
                                    imageVector = if (showToken) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                    contentDescription = if (showToken) strings.certHideToken else strings.certShowToken
                                )
                            }
                        },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("duckdns_token_input")
                    )
                }
            } else {
                OutlinedTextField(
                    value = domainInput,
                    onValueChange = { domainInput = it },
                    label = { Text(strings.certDuckNameLabel) },
                    placeholder = { Text("babycare-silva") },
                    supportingText = {
                        Text(
                            text = when {
                                domainInput.isBlank() -> strings.certDuckNameHint
                                domainValid -> "$normalizedPreview.duckdns.org"
                                else -> strings.certDuckNameInvalid
                            },
                            color = if (domainInput.isNotBlank() && !domainValid) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    isError = domainInput.isNotBlank() && !domainValid,
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("duckdns_domain_input")
                )
                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = { tokenInput = it },
                    label = { Text(strings.certDuckTokenLabel) },
                    placeholder = { Text(strings.certDuckTokenPlaceholder) },
                    visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(
                            onClick = { showToken = !showToken },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(
                                imageVector = if (showToken) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = if (showToken) strings.certHideToken else strings.certShowToken
                            )
                        }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("duckdns_token_input")
                )
            }

            if (httpsServers.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = strings.certTargetHttpsLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        httpsServers.forEach { srv ->
                            FilterChip(
                                selected = srv.id == selectedServer?.id,
                                onClick = { selectedServerId = srv.id },
                                label = {
                                    Text("${srv.name} (:${srv.port})", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            )
                        }
                    }
                }
            } else {
                Surface(
                    color = AmberWarn.copy(alpha = 0.12f),
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, AmberWarn.copy(alpha = 0.4f))
                ) {
                    Text(
                        text = strings.certTargetHttpsMissing,
                        style = MaterialTheme.typography.bodySmall,
                        color = AmberWarn,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Checkbox(
                    checked = tosChecked,
                    onCheckedChange = { tosChecked = it },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("letsencrypt_tos_checkbox")
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = strings.certTosAccept,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = AcmeDuckDnsManager.LETS_ENCRYPT_TOS_URL,
                        style = MaterialTheme.typography.labelSmall.copy(textDecoration = TextDecoration.Underline),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clickable(onClick = onOpenTosUrl)
                            .padding(vertical = 4.dp)
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        val next = !autoRenewChecked
                        autoRenewChecked = next
                        onToggleAutoRenew(next)
                    }
            ) {
                Checkbox(
                    checked = autoRenewChecked,
                    onCheckedChange = { next ->
                        autoRenewChecked = next
                        onToggleAutoRenew(next)
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("duckdns_auto_renew_checkbox")
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = strings.certAutoRenewCheckboxTitle,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = strings.certAutoRenewCheckboxSub,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (acmeState.isRequesting) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(
                        text = acmeState.progressMessage ?: strings.certRequestingProgress,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    CertMetaRow(
                        label = strings.certPublishedIp,
                        value = acmeState.lastPublishedIp ?: strings.certNotUpdatedYet
                    )
                    CertMetaRow(
                        label = strings.certValidityLabel,
                        value = if (acmeState.certValidUntil > 0L) {
                            val daysLeft = ((acmeState.certValidUntil - System.currentTimeMillis()) / 86_400_000L).coerceAtLeast(0L)
                            "${Formatters.formatDate(acmeState.certValidFrom)} → ${Formatters.formatDate(acmeState.certValidUntil)} (${daysLeft}d)"
                        } else {
                            strings.certNoCertIssued
                        }
                    )
                    if (!acmeState.certSubjectCn.isNullOrBlank()) {
                        CertMetaRow(label = strings.certIssuedDomain, value = acmeState.certSubjectCn)
                    }
                    if (autoRenewChecked) {
                        val attempts = acmeState.effectiveAutoRenewAttemptCount()
                        val autoRenewStatusText = when {
                            acmeState.certValidUntil <= 0L -> strings.certAutoRenewWaitingFirst
                            attempts >= AcmeDuckDnsManager.MAX_AUTO_RENEW_ATTEMPTS -> String.format(
                                Locale.US,
                                strings.certAutoRenewExhaustedFmt,
                                attempts,
                                AcmeDuckDnsManager.MAX_AUTO_RENEW_ATTEMPTS
                            )
                            attempts > 0 -> String.format(
                                Locale.US,
                                strings.certAutoRenewRetryingFmt,
                                attempts,
                                AcmeDuckDnsManager.MAX_AUTO_RENEW_ATTEMPTS
                            )
                            else -> {
                                val daysUntilWindow = ((acmeState.certValidUntil - AcmeDuckDnsManager.RENEWAL_THRESHOLD_MS - System.currentTimeMillis()) / 86_400_000L)
                                if (daysUntilWindow > 0L) {
                                    String.format(Locale.US, strings.certAutoRenewInDaysFmt, daysUntilWindow)
                                } else {
                                    strings.certAutoRenewDueSoon
                                }
                            }
                        }
                        CertMetaRow(
                            label = strings.certAutoRenewStatusLabel,
                            value = autoRenewStatusText
                        )
                    }
                    if (isCertActive && publicUrl != null) {
                        Spacer(modifier = Modifier.height(2.dp))
                        HostChip(
                            host = acmeState.fullDomain,
                            isHttps = true,
                            port = selectedServer!!.port,
                            path = "/",
                            badge = strings.certPublicHttpsBadge,
                            accent = EmeraldPulse,
                            onCopy = { onCopyPublicUrl(publicUrl) },
                            onOpen = { onOpenPublicUrl(publicUrl) }
                        )
                    }
                    if (!acmeState.lastError.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = MaterialTheme.shapes.small
                        ) {
                            Text(
                                text = String.format(Locale.US, strings.certLastErrorFmt, acmeState.lastError),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(8.dp)
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        onRequestCertNow(
                            domainInput,
                            tokenInput,
                            tosChecked,
                            selectedServer?.id,
                            autoRenewChecked
                        )
                    },
                    enabled = !acmeState.isRequesting && domainValid && tokenInput.isNotBlank() && tosChecked && selectedServer != null,
                    modifier = Modifier
                        .weight(1.35f)
                        .minimumInteractiveComponentSize()
                        .testTag("request_public_cert_button")
                ) {
                    Text(strings.certRequestNowBtn, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = {
                        onSaveConfig(
                            domainInput,
                            tokenInput,
                            tosChecked,
                            selectedServer?.id,
                            autoRenewChecked
                        )
                    },
                    enabled = !acmeState.isRequesting,
                    modifier = Modifier
                        .weight(0.85f)
                        .minimumInteractiveComponentSize()
                        .testTag("save_duckdns_button")
                ) {
                    Text(strings.certSaveIpBtn, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
