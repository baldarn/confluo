package it.farnararo.confluo.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.farnararo.confluo.model.BridgeCategory
import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.BridgeStatus
import it.farnararo.confluo.model.InitialSyncState
import it.farnararo.confluo.model.CountryDialCode
import it.farnararo.confluo.model.PhoneCountryCodes
import it.farnararo.confluo.ui.components.BridgeCookieWebViewDialog
import it.farnararo.confluo.ui.components.BridgeCookieWebViewMode
import it.farnararo.confluo.ui.components.AirbnbWebViewDialog
import it.farnararo.confluo.ui.components.EbayWebViewDialog
import it.farnararo.confluo.ui.components.EmailLoginDialog
import it.farnararo.confluo.ui.components.EmailLoginFormState
import it.farnararo.confluo.ui.components.emailLoginErrorMessage
import it.farnararo.confluo.ui.components.SubitoWebViewDialog
import it.farnararo.confluo.ui.components.VintedWebViewDialog
import it.farnararo.confluo.ui.components.WallapopWebViewDialog
import it.farnararo.confluo.ui.theme.ConfluoBackground
import it.farnararo.confluo.ui.theme.ConfluoError
import it.farnararo.confluo.ui.theme.ConfluoPrimary
import it.farnararo.confluo.ui.theme.ConfluoSuccess
import it.farnararo.confluo.ui.theme.ConfluoSurface
import it.farnararo.confluo.ui.theme.ConfluoSurfaceElevated
import it.farnararo.confluo.ui.theme.ConfluoTextPrimary
import it.farnararo.confluo.ui.theme.ConfluoTextSecondary
import it.farnararo.confluo.ui.theme.ConfluoWarning

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BridgesScreen(
    bridges: List<BridgeStatus>,
    initialSyncState: InitialSyncState,
    wizardState: BridgeWizardState?,
    onBack: () -> Unit,
    onOpenBotRoom: (String) -> Unit,
    onConnectAiBot: (botUserId: String, displayName: String) -> Unit,
    onDisconnectAiBot: (BridgeStatus) -> Unit,
    onStartWizard: (BridgeStatus) -> Unit,
    onSwitchWizardToLink: () -> Unit,
    onSendWizardCommand: (String) -> Unit,
    onRetryWizard: () -> Unit = {},
    onCloseWizard: () -> Unit,
    onRefreshProvisioning: () -> Unit = {},
) {
    LaunchedEffect(Unit) {
        onRefreshProvisioning()
    }
    var query by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf<BridgeCategory?>(null) }
    var aiDisconnectTarget by remember { mutableStateOf<BridgeStatus?>(null) }
    var activationRequiredTarget by remember { mutableStateOf<BridgeStatus?>(null) }
    val displayCategories = remember {
        listOf(
            BridgeCategory.MESSAGING,
            BridgeCategory.SOCIAL,
            BridgeCategory.MARKETPLACE,
            BridgeCategory.AI,
        )
    }
    val filtered = remember(bridges, query, selectedCategory) {
        bridges.filter { bridge ->
            val matchesCategory = selectedCategory == null || bridge.network.category == selectedCategory
            val matchesQuery = query.isBlank() ||
                bridge.network.displayName.contains(query, ignoreCase = true) ||
                bridge.network.category.label.contains(query, ignoreCase = true)
            matchesCategory && matchesQuery
        }
    }
    val grouped = remember(filtered, displayCategories) {
        displayCategories.mapNotNull { cat ->
            val list = filtered
                .filter { it.network.category == cat }
                .sortedWith(
                    compareBy<BridgeStatus> { it.isWorkInProgress }
                        .thenBy { it.requiresServerActivation }
                        .thenBy { !it.isConnected },
                )
            if (list.isEmpty()) null else cat to list
        }
    }
    val connectedCount = remember(bridges) { bridges.count { it.isConnected } }
    val availableCount = remember(bridges) {
        bridges.count { !it.isConnected && !it.isWorkInProgress && !it.requiresServerActivation }
    }

    Scaffold(
        containerColor = ConfluoBackground,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ConfluoSurface),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Indietro",
                            tint = ConfluoTextPrimary,
                        )
                    }
                },
                title = {
                    Text("Sorgenti", color = ConfluoTextPrimary, fontWeight = FontWeight.Bold)
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Cerca app o assistente AI...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusCounterChip(
                    label = "$connectedCount collegati",
                    color = ConfluoSuccess,
                )
                StatusCounterChip(
                    label = "$availableCount disponibili",
                    color = ConfluoPrimary,
                )
            }

            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "cat_all") {
                    CategoryFilterChip(
                        label = "Tutti",
                        selected = selectedCategory == null,
                        onClick = { selectedCategory = null },
                    )
                }
                items(displayCategories, key = { it.name }) { cat ->
                    CategoryFilterChip(
                        label = cat.label,
                        selected = selectedCategory == cat,
                        onClick = {
                            selectedCategory = if (selectedCategory == cat) null else cat
                        },
                    )
                }
            }

            val syncingBridges = remember(bridges, initialSyncState) {
                bridges.filter { it.isConnected && it.isSyncing }
            }
            if (syncingBridges.isNotEmpty() || initialSyncState.isAutoJoining || initialSyncState.recentSyncNetworks.isNotEmpty()) {
                val names = (syncingBridges.map { it.network } + initialSyncState.autoJoinNetworks + initialSyncState.recentSyncNetworks.keys)
                    .distinct()
                    .joinToString(", ") { it.displayName }
                val importedCount = initialSyncState.recentSyncNetworks.values.sum()
                Surface(
                    color = ConfluoWarning.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ConfluoWarning.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        CircularProgressIndicator(
                            color = ConfluoWarning,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = when {
                                initialSyncState.isAutoJoining ->
                                    "Sync iniziale in corso (${initialSyncState.autoJoinCompleted}/${initialSyncState.autoJoinTotal}): $names"
                                initialSyncState.recentSyncNetworks.isNotEmpty() && importedCount > 0 ->
                                    "Sincronizzazione $names in corso ($importedCount chat importate)..."
                                else ->
                                    "Sync iniziale in corso per $names..."
                            },
                            color = ConfluoTextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                grouped.forEach { (category, itemsInCategory) ->
                    item(key = "header_${category.name}") {
                        Text(
                            text = category.label,
                            color = ConfluoTextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                        )
                    }
                    items(itemsInCategory, key = { it.network.name }) { bridge ->
                        BridgeAccountCard(
                            bridge = bridge,
                            onOpenBotRoom = onOpenBotRoom,
                            onConnectAiBot = onConnectAiBot,
                            onDisconnectAiBot = { aiDisconnectTarget = it },
                            onStartWizard = onStartWizard,
                            onRequireServerActivation = { activationRequiredTarget = it },
                        )
                    }
                }
            }
        }
    }

    if (wizardState != null) {
        BridgeWizardDialog(
            state = wizardState,
            onSendCommand = onSendWizardCommand,
            onSwitchToLink = onSwitchWizardToLink,
            onRetry = onRetryWizard,
            onDismiss = onCloseWizard,
        )
    }

    activationRequiredTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { activationRequiredTarget = null },
            containerColor = ConfluoSurface,
            titleContentColor = ConfluoTextPrimary,
            textContentColor = ConfluoTextPrimary,
            title = {
                Text("${target.network.displayName} non attivo sul server", fontWeight = FontWeight.Bold)
            },
            text = {
                Text(
                    text = "Il container per ${target.network.displayName} non risulta ancora attivo sul tuo server. " +
                        "Attivalo prima dall'app desktop Confluo (Linux, macOS o Windows) oppure dal tuo server / Home Assistant; " +
                        "una volta attivo potrai collegarlo e gestirlo anche da qui.",
                    color = ConfluoTextSecondary,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRefreshProvisioning()
                        activationRequiredTarget = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                ) {
                    Text("Ricontrolla", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { activationRequiredTarget = null }) {
                    Text("Chiudi", color = ConfluoTextSecondary)
                }
            },
        )
    }

    aiDisconnectTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { aiDisconnectTarget = null },
            containerColor = ConfluoSurface,
            titleContentColor = ConfluoTextPrimary,
            textContentColor = ConfluoTextPrimary,
            title = {
                Text("Scollega ${target.network.displayName}", fontWeight = FontWeight.Bold)
            },
            text = {
                Text(
                    text = "Vuoi scollegare l'assistente ${target.network.displayName} e uscire dalla chat?",
                    color = ConfluoTextSecondary,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDisconnectAiBot(target)
                        aiDisconnectTarget = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ConfluoError),
                ) {
                    Text("Scollega", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { aiDisconnectTarget = null }) {
                    Text("Annulla", color = ConfluoTextSecondary)
                }
            },
        )
    }
}

@Composable
private fun StatusCounterChip(label: String, color: Color) {
    Surface(
        color = color.copy(alpha = 0.14f),
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, color.copy(alpha = 0.35f)),
    ) {
        Text(
            text = label,
            color = color,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun CategoryFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        color = if (selected) ConfluoPrimary else ConfluoSurfaceElevated,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(
            1.dp,
            if (selected) ConfluoPrimary else ConfluoTextSecondary.copy(alpha = 0.25f),
        ),
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else ConfluoTextSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun BridgeAccountCard(
    bridge: BridgeStatus,
    onOpenBotRoom: (String) -> Unit,
    onConnectAiBot: (botUserId: String, displayName: String) -> Unit,
    onDisconnectAiBot: (BridgeStatus) -> Unit,
    onStartWizard: (BridgeStatus) -> Unit,
    onRequireServerActivation: (BridgeStatus) -> Unit,
) {
    val border = when {
        bridge.isConnected -> BorderStroke(1.dp, ConfluoSuccess.copy(alpha = 0.55f))
        bridge.requiresServerActivation -> BorderStroke(1.dp, ConfluoTextSecondary.copy(alpha = 0.25f))
        !bridge.isWorkInProgress -> BorderStroke(1.dp, ConfluoPrimary.copy(alpha = 0.4f))
        else -> null
    }
    val cardColor = when {
        bridge.isConnected -> ConfluoSuccess.copy(alpha = 0.08f)
        else -> ConfluoSurfaceElevated
    }

    val cardAction: (() -> Unit)? = when {
        bridge.isWorkInProgress -> null
        bridge.requiresServerActivation -> {
            { onRequireServerActivation(bridge) }
        }
        bridge.network.category == BridgeCategory.AI -> {
            if (bridge.isConnected && bridge.roomId != null) {
                { onOpenBotRoom(bridge.roomId) }
            } else {
                { onConnectAiBot(bridge.botUserId, bridge.network.displayName) }
            }
        }
        else -> {
            { onStartWizard(bridge) }
        }
    }

    Surface(
        color = cardColor,
        shape = RoundedCornerShape(14.dp),
        border = border,
        modifier = Modifier
            .fillMaxWidth()
            .alpha(
                when {
                    bridge.isWorkInProgress -> 0.5f
                    bridge.requiresServerActivation -> 0.72f
                    else -> 1f
                },
            )
            .then(
                if (cardAction != null) {
                    Modifier.clickable(onClick = cardAction)
                } else {
                    Modifier
                },
            ),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(bridge.network.badgeColor),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = bridge.network.shortLabel,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = bridge.network.displayName,
                    color = ConfluoTextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                )
                Spacer(modifier = Modifier.height(3.dp))
                when {
                    bridge.isConnected && bridge.isSyncing -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(ConfluoWarning.copy(alpha = 0.18f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            CircularProgressIndicator(
                                color = ConfluoWarning,
                                strokeWidth = 1.6.dp,
                                modifier = Modifier.size(10.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Sync iniziale",
                                color = ConfluoWarning,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                    bridge.isConnected -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(ConfluoSuccess.copy(alpha = 0.18f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = ConfluoSuccess,
                                modifier = Modifier.size(12.dp),
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = "Collegato",
                                color = ConfluoSuccess,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                    bridge.requiresServerActivation -> {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(ConfluoTextSecondary.copy(alpha = 0.16f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "Solo desktop / server",
                                color = ConfluoTextSecondary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                    !bridge.isWorkInProgress -> {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(ConfluoWarning.copy(alpha = 0.16f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "Non collegato",
                                color = ConfluoWarning,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = bridge.summary,
                    color = ConfluoTextSecondary,
                    fontSize = 12.sp,
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            when {
                bridge.isWorkInProgress -> {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(ConfluoWarning.copy(alpha = 0.14f))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "In arrivo",
                            color = ConfluoWarning,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                bridge.requiresServerActivation -> {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(ConfluoTextSecondary.copy(alpha = 0.14f))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "Da attivare",
                            color = ConfluoTextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                bridge.network.category == BridgeCategory.AI -> {
                    if (bridge.isConnected && bridge.roomId != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            OutlinedButton(
                                onClick = { onOpenBotRoom(bridge.roomId) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text("Apri", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                            IconButton(
                                onClick = { onDisconnectAiBot(bridge) },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.LinkOff,
                                    contentDescription = "Scollega ${bridge.network.displayName}",
                                    tint = ConfluoError,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    } else {
                        Button(
                            onClick = { onConnectAiBot(bridge.botUserId, bridge.network.displayName) },
                            colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        ) {
                            Text("Collega", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                bridge.isConnected -> {
                    OutlinedButton(
                        onClick = { onStartWizard(bridge) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text("Gestisci", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                else -> {
                    Button(
                        onClick = { onStartWizard(bridge) },
                        colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text("Collega", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun BridgeWizardDialog(
    state: BridgeWizardState,
    onSendCommand: (String) -> Unit,
    onSwitchToLink: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    var inputText by remember(state.step, state.botMessage) { mutableStateOf("") }
    var confirmDisconnect by remember(state.step, state.bridge.network) { mutableStateOf(false) }
    var syncSent by remember(state.step, state.bridge.network) { mutableStateOf(false) }
    val network = state.bridge.network
    val titleText = when (state.step) {
        WizardStep.MANAGE_CONNECTED, WizardStep.SELECT_LOGOUT_LOGIN -> "Gestisci ${network.displayName}"
        WizardStep.DISCONNECT_SUCCESS -> "${network.displayName} scollegato"
        else -> "Collega ${network.displayName}"
    }
    val supportsQrAndPhone = network in setOf(
        BridgeNetwork.WHATSAPP,
        BridgeNetwork.TELEGRAM,
        BridgeNetwork.SIGNAL,
        BridgeNetwork.GOOGLE_MESSAGES,
    )
    val emailLoginForm = remember(network) { EmailLoginFormState() }

    if (network == BridgeNetwork.EMAIL &&
        (state.step == WizardStep.CHOOSING_METHOD || state.step == WizardStep.BOT_PROMPT)
    ) {
        EmailLoginDialog(
            form = emailLoginForm,
            errorMessage = emailLoginErrorMessage(state.botMessage).takeIf { state.step == WizardStep.BOT_PROMPT },
            onSubmit = onSendCommand,
            onDismiss = onDismiss,
        )
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ConfluoSurface,
        titleContentColor = ConfluoTextPrimary,
        textContentColor = ConfluoTextPrimary,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(network.badgeColor),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(network.shortLabel, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                }
                Spacer(modifier = Modifier.width(10.dp))
                Text(titleText, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth(),
            ) {
                when (state.step) {
                    WizardStep.MANAGE_CONNECTED -> {
                        Text(
                            text = state.bridge.summary,
                            color = ConfluoTextSecondary,
                            fontSize = 13.sp,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (!confirmDisconnect) {
                            Button(
                                onClick = { confirmDisconnect = true },
                                colors = ButtonDefaults.buttonColors(containerColor = ConfluoError),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Default.LinkOff, contentDescription = null, tint = Color.White)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Scollega account", color = Color.White, fontWeight = FontWeight.SemiBold)
                            }
                            if (network.category != BridgeCategory.AI && network != BridgeNetwork.MATRIX) {
                                OutlinedButton(
                                    onClick = {
                                        onSendCommand("sync")
                                        syncSent = true
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(if (syncSent) "Sincronizzazione avviata" else "Sincronizza chat")
                                }
                            }
                            TextButton(
                                onClick = onSwitchToLink,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    "Ricollega o aggiungi un altro account",
                                    color = ConfluoTextSecondary,
                                    fontSize = 12.sp,
                                )
                            }
                        } else {
                            Surface(
                                color = ConfluoError.copy(alpha = 0.12f),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, ConfluoError.copy(alpha = 0.4f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "Vuoi davvero scollegare ${network.displayName}? Non riceverai più nuovi messaggi da questa rete finché non la ricolleghi.",
                                    color = ConfluoTextPrimary,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                OutlinedButton(
                                    onClick = { confirmDisconnect = false },
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Annulla")
                                }
                                Button(
                                    onClick = { onSendCommand("logout") },
                                    colors = ButtonDefaults.buttonColors(containerColor = ConfluoError),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Conferma", color = Color.White, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }

                    WizardStep.SELECT_LOGOUT_LOGIN -> {
                        Text(
                            text = "Seleziona l'account ${network.displayName} da scollegare:",
                            color = ConfluoTextSecondary,
                            fontSize = 13.sp,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        state.logoutLogins.forEach { login ->
                            Button(
                                onClick = { onSendCommand("logout ${login.id}") },
                                colors = ButtonDefaults.buttonColors(containerColor = ConfluoError),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Scollega ${login.label}", color = Color.White, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    WizardStep.CHOOSING_METHOD -> {
                        Text(
                            text = "Scegli come collegare il tuo account ${network.displayName}:",
                            color = ConfluoTextSecondary,
                            fontSize = 13.sp,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (supportsQrAndPhone) {
                            Button(
                                onClick = { onSendCommand("login phone") },
                                colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Default.Phone, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Collega con numero di telefono")
                            }
                            TextButton(
                                onClick = { onSendCommand("login qr") },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Default.QrCode2, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    "Hai un secondo dispositivo? Usa QR",
                                    color = ConfluoTextSecondary,
                                    fontSize = 12.sp,
                                )
                            }
                            if (network == BridgeNetwork.TELEGRAM) {
                                var showTelegramGuide by remember { mutableStateOf(false) }
                                val uriHandler = LocalUriHandler.current
                                Surface(
                                    color = ConfluoSurfaceElevated,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { showTelegramGuide = !showTelegramGuide }
                                            .padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = if (showTelegramGuide) {
                                                "▾ Prerequisito sul server: api_id e api_hash Telegram"
                                            } else {
                                                "▸ Prerequisito sul server: api_id e api_hash Telegram"
                                            },
                                            color = ConfluoTextSecondary,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                        if (showTelegramGuide) {
                                            Text(
                                                text = "Se il bridge Telegram non risponde, crea la tua app gratuita una sola volta:\n" +
                                                    "1. Apri my.telegram.org/apps nel browser.\n" +
                                                    "2. Accedi col tuo numero Telegram (es. +39...) e conferma col codice ricevuto in Telegram.\n" +
                                                    "3. Clicca \"API development tools\".\n" +
                                                    "4. Compila App title (es. Confluo), Short name (es. confluo), Platform: Desktop e premi \"Create application\" (se compare ERROR disattiva VPN/ad-blocker).\n" +
                                                    "5. Inserisci api_id e api_hash nel server (Docker o add-on Home Assistant) e riavvia il bridge.",
                                                color = ConfluoTextSecondary,
                                                fontSize = 11.sp,
                                                lineHeight = 16.sp,
                                            )
                                            TextButton(
                                                onClick = { uriHandler.openUri("https://my.telegram.org/apps") },
                                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp),
                                            ) {
                                                Text(
                                                    text = "Apri my.telegram.org/apps",
                                                    color = ConfluoPrimary,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } else if (network == BridgeNetwork.INSTAGRAM) {
                            Button(
                                onClick = { onSendCommand("login android") },
                                colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Accedi con username e password")
                            }
                            TextButton(
                                onClick = { onSendCommand("login") },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    "Altri metodi di accesso",
                                    color = ConfluoTextSecondary,
                                    fontSize = 12.sp,
                                )
                            }
                        } else if (network == BridgeNetwork.LINKEDIN) {
                            Button(
                                onClick = { onSendCommand("login cookies") },
                                colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Accedi con LinkedIn (browser integrato)")
                            }
                        } else if (network == BridgeNetwork.MESSENGER) {
                            Button(
                                onClick = { onSendCommand("login") },
                                colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Accedi con Messenger (browser integrato)")
                            }
                        } else {
                            Button(
                                onClick = { onSendCommand("login") },
                                colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Avvia collegamento guidato")
                            }
                        }
                    }

                    WizardStep.CONNECTING_ROOM, WizardStep.WAITING_BOT -> {
                        CircularProgressIndicator(color = ConfluoPrimary)
                        Text(
                            text = if (state.step == WizardStep.CONNECTING_ROOM) {
                                "Preparazione collegamento con ${network.displayName}..."
                            } else {
                                "Connessione con ${network.displayName} in corso..."
                            },
                            color = ConfluoTextSecondary,
                            fontSize = 13.sp,
                        )
                    }

                    WizardStep.SHOWING_QR -> {
                        val bitmap = remember(state.qrImageBytes) {
                            state.qrImageBytes?.let {
                                BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap()
                            }
                        }
                        if (bitmap != null) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color.White)
                                    .padding(12.dp),
                            ) {
                                Image(
                                    bitmap = bitmap,
                                    contentDescription = "QR Code",
                                    modifier = Modifier.size(220.dp),
                                )
                            }
                        }
                        Text(
                            text = "Apri ${network.displayName} sul telefono e inquadra questo codice QR.",
                            color = ConfluoTextSecondary,
                            fontSize = 13.sp,
                        )
                        OutlinedButton(
                            onClick = { onSendCommand("login qr") },
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text("Rigenera QR")
                        }
                    }

                    WizardStep.BOT_PROMPT -> {
                        val botText = state.botMessage.orEmpty()
                        val parsed = remember(network, botText) {
                            BridgePromptParser.parse(network, botText)
                        }
                        val clipboardManager = LocalClipboardManager.current
                        val context = LocalContext.current
                        var selectedCountry by remember { mutableStateOf(PhoneCountryCodes.inferDefaultCountry(context)) }
                        var showCountryPicker by remember { mutableStateOf(false) }

                        val submitInput: (Boolean) -> Unit = { isPhone ->
                            val payload = if (isPhone) {
                                PhoneCountryCodes.composePhoneNumber(selectedCountry.dialCode, inputText)
                            } else {
                                inputText.trim()
                            }
                            if (payload.isNotBlank()) {
                                onSendCommand(payload)
                                inputText = ""
                            }
                        }

                        when (parsed) {
                            is SourceWizardPrompt.PairingCode -> {
                                var copied by remember(parsed.code) { mutableStateOf(false) }
                                Surface(
                                    color = ConfluoPrimary.copy(alpha = 0.14f),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, ConfluoPrimary.copy(alpha = 0.45f)),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            SelectionContainer {
                                                Text(
                                                    text = parsed.code,
                                                    color = ConfluoTextPrimary,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 20.sp,
                                                    letterSpacing = 1.5.sp,
                                                )
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    clipboardManager.setText(AnnotatedString(parsed.code))
                                                    copied = true
                                                },
                                                shape = RoundedCornerShape(8.dp),
                                            ) {
                                                Icon(
                                                    imageVector = if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                                                    contentDescription = "Copia codice",
                                                    modifier = Modifier.size(16.dp),
                                                )
                                                Spacer(Modifier.width(6.dp))
                                                Text(if (copied) "Copiato" else "Copia")
                                            }
                                        }
                                        Text(
                                            text = parsed.instruction,
                                            color = ConfluoTextSecondary,
                                            fontSize = 12.sp,
                                        )
                                    }
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    CircularProgressIndicator(
                                        color = ConfluoPrimary,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = "In attesa di conferma da ${network.displayName}...",
                                        color = ConfluoTextSecondary,
                                        fontSize = 12.sp,
                                    )
                                }
                            }

                            is SourceWizardPrompt.BrowserFallbackChoice -> {
                                Text(
                                    text = "Scegli come continuare l'accesso a ${network.displayName}:",
                                    color = ConfluoTextSecondary,
                                    fontSize = 13.sp,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Button(
                                    onClick = { onSendCommand("Continue in browser") },
                                    colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Continua nel browser")
                                }
                                TextButton(
                                    onClick = { onSendCommand("Try email and password again") },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Riprova con email e password", color = ConfluoTextSecondary, fontSize = 12.sp)
                                }
                            }

                            is SourceWizardPrompt.MessengerFlowChoice -> {
                                Text(
                                    text = "Scegli il tipo di account con cui accedere:",
                                    color = ConfluoTextSecondary,
                                    fontSize = 13.sp,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                parsed.options.forEach { flow ->
                                    val label = if (flow.equals("facebook", ignoreCase = true)) "Facebook" else "Messenger"
                                    Button(
                                        onClick = { onSendCommand("login $flow") },
                                        colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text("Continua con $label")
                                    }
                                }
                            }

                            is SourceWizardPrompt.WebLogin -> {
                                var showWebView by remember(state.step, state.botMessage) { mutableStateOf(true) }
                                Text(
                                    text = "Accedi al tuo account ${network.displayName} nel browser integrato. Il collegamento si completerà automaticamente.",
                                    color = ConfluoTextSecondary,
                                    fontSize = 13.sp,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Button(
                                    onClick = { showWebView = true },
                                    colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Accedi a ${network.displayName}")
                                }
                                if (showWebView) {
                                    when (network) {
                                        BridgeNetwork.LINKEDIN, BridgeNetwork.MESSENGER -> {
                                            BridgeCookieWebViewDialog(
                                                mode = if (network == BridgeNetwork.MESSENGER) {
                                                    BridgeCookieWebViewMode.MESSENGER
                                                } else {
                                                    BridgeCookieWebViewMode.LINKEDIN
                                                },
                                                preferMessengerDomain = parsed.preferMessengerDomain,
                                                onCapturedJson = { json ->
                                                    showWebView = false
                                                    onSendCommand(json)
                                                },
                                                onDismiss = { showWebView = false },
                                            )
                                        }
                                        BridgeNetwork.EBAY -> {
                                            EbayWebViewDialog(
                                                authorizeUrl = parsed.authorizeUrl,
                                                onCapturedJson = { json ->
                                                    showWebView = false
                                                    onSendCommand("login $json")
                                                },
                                                onDismiss = { showWebView = false },
                                            )
                                        }
                                        BridgeNetwork.SUBITO -> {
                                            SubitoWebViewDialog(
                                                onCapturedJson = { json ->
                                                    showWebView = false
                                                    onSendCommand("login $json")
                                                },
                                                onDismiss = { showWebView = false },
                                            )
                                        }
                                        BridgeNetwork.VINTED -> {
                                            VintedWebViewDialog(
                                                onCapturedJson = { json ->
                                                    showWebView = false
                                                    onSendCommand("login $json")
                                                },
                                                onDismiss = { showWebView = false },
                                            )
                                        }
                                        BridgeNetwork.AIRBNB -> {
                                            AirbnbWebViewDialog(
                                                onCapturedJson = { json ->
                                                    showWebView = false
                                                    onSendCommand("login $json")
                                                },
                                                onDismiss = { showWebView = false },
                                            )
                                        }
                                        BridgeNetwork.WALLAPOP -> {
                                            WallapopWebViewDialog(
                                                onCapturedJson = { json ->
                                                    showWebView = false
                                                    onSendCommand("login $json")
                                                },
                                                onDismiss = { showWebView = false },
                                            )
                                        }
                                        else -> Unit
                                    }
                                }
                            }

                            is SourceWizardPrompt.PhoneInput -> {
                                Text(
                                    text = parsed.instruction,
                                    color = ConfluoTextSecondary,
                                    fontSize = 13.sp,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    OutlinedButton(
                                        onClick = { showCountryPicker = true },
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 14.dp),
                                    ) {
                                        Text(
                                            text = "${selectedCountry.flag} ${selectedCountry.dialCode}",
                                            fontWeight = FontWeight.SemiBold,
                                            color = ConfluoTextPrimary,
                                        )
                                        Icon(
                                            imageVector = Icons.Default.ArrowDropDown,
                                            contentDescription = "Cambia prefisso",
                                            tint = ConfluoTextSecondary,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    OutlinedTextField(
                                        value = inputText,
                                        onValueChange = { inputText = it },
                                        label = { Text("Numero di telefono") },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(
                                            keyboardType = KeyboardType.Phone,
                                            imeAction = ImeAction.Done,
                                        ),
                                        keyboardActions = KeyboardActions(onDone = { submitInput(true) }),
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                Button(
                                    onClick = { submitInput(true) },
                                    colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Continua")
                                }
                                if (showCountryPicker) {
                                    CountryPickerDialog(
                                        selected = selectedCountry,
                                        onSelect = {
                                            selectedCountry = it
                                            showCountryPicker = false
                                        },
                                        onDismiss = { showCountryPicker = false },
                                    )
                                }
                            }

                            is SourceWizardPrompt.EmailOrUsername -> {
                                Text(
                                    text = parsed.instruction,
                                    color = ConfluoTextSecondary,
                                    fontSize = 13.sp,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = inputText,
                                    onValueChange = { inputText = it },
                                    label = { Text("Email o nome utente") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Email,
                                        imeAction = ImeAction.Done,
                                    ),
                                    keyboardActions = KeyboardActions(onDone = { submitInput(false) }),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Button(
                                    onClick = { submitInput(false) },
                                    colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Continua")
                                }
                            }

                            is SourceWizardPrompt.Password -> {
                                Text(
                                    text = parsed.instruction,
                                    color = ConfluoTextSecondary,
                                    fontSize = 13.sp,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = inputText,
                                    onValueChange = { inputText = it },
                                    label = { Text(if (parsed.isTwoFactor) "Password 2FA" else "Password") },
                                    singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(),
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Password,
                                        imeAction = ImeAction.Done,
                                    ),
                                    keyboardActions = KeyboardActions(onDone = { submitInput(false) }),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Button(
                                    onClick = { submitInput(false) },
                                    colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Accedi")
                                }
                            }

                            is SourceWizardPrompt.VerificationCode -> {
                                Surface(
                                    color = ConfluoPrimary.copy(alpha = 0.12f),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, ConfluoPrimary.copy(alpha = 0.35f)),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text = parsed.instruction,
                                        color = ConfluoTextPrimary,
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(12.dp),
                                    )
                                }
                                OutlinedTextField(
                                    value = inputText,
                                    onValueChange = { inputText = it },
                                    label = { Text(parsed.fieldLabel) },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                    keyboardActions = KeyboardActions(onDone = { submitInput(false) }),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Button(
                                    onClick = { submitInput(false) },
                                    colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Verifica")
                                }
                            }

                            is SourceWizardPrompt.GenericInput -> {
                                Text(
                                    text = parsed.instruction,
                                    color = ConfluoTextSecondary,
                                    fontSize = 13.sp,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = inputText,
                                    onValueChange = { inputText = it },
                                    label = { Text(parsed.fieldLabel) },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                    keyboardActions = KeyboardActions(onDone = { submitInput(false) }),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Button(
                                    onClick = { submitInput(false) },
                                    colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Continua")
                                }
                            }
                        }
                    }

                    WizardStep.SUCCESS -> {
                        val accountLabel = remember(state.botMessage) {
                            BridgePromptParser.extractConnectedAccountLabel(state.botMessage)
                        }
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = ConfluoSuccess,
                            modifier = Modifier.size(48.dp),
                        )
                        Text(
                            text = "${network.displayName} collegato!",
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                        )
                        if (accountLabel != null) {
                            Text(
                                text = "Account: $accountLabel",
                                color = ConfluoTextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        if (network.category != BridgeCategory.AI && network != BridgeNetwork.MATRIX) {
                            Text(
                                text = "Le chat e i messaggi precedenti arriveranno progressivamente nella Inbox nei prossimi 1–2 minuti.",
                                color = ConfluoTextSecondary,
                                fontSize = 12.sp,
                            )
                        }
                    }

                    WizardStep.DISCONNECT_SUCCESS -> {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = ConfluoSuccess,
                            modifier = Modifier.size(48.dp),
                        )
                        Text(
                            text = "${network.displayName} scollegato!",
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                        )
                        Text(
                            text = "Puoi ricollegare il tuo account in qualsiasi momento da questa schermata.",
                            color = ConfluoTextSecondary,
                            fontSize = 12.sp,
                        )
                    }

                    WizardStep.ERROR -> {
                        Text(
                            text = state.errorMessage ?: "Errore durante il collegamento con ${network.displayName}. Riprova.",
                            color = ConfluoError,
                            fontSize = 13.sp,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (state.step == WizardStep.SUCCESS || state.step == WizardStep.DISCONNECT_SUCCESS) {
                TextButton(onClick = onDismiss) {
                    Text("Fatto", color = ConfluoPrimary, fontWeight = FontWeight.Bold)
                }
            } else if (state.step == WizardStep.ERROR) {
                TextButton(onClick = onRetry) {
                    Text("Riprova", color = ConfluoPrimary, fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Chiudi", color = ConfluoTextSecondary)
            }
        },
    )
}

@Composable
private fun CountryPickerDialog(
    selected: CountryDialCode,
    onSelect: (CountryDialCode) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            PhoneCountryCodes.all
        } else {
            PhoneCountryCodes.all.filter {
                it.name.lowercase().contains(q) ||
                    it.iso.lowercase().contains(q) ||
                    it.dialCode.contains(q)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ConfluoSurface,
        title = { Text("Seleziona prefisso", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Cerca paese o prefisso (es. Italia, +39)") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(300.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(filtered, key = { it.iso }) { country ->
                        val isSelected = country.iso == selected.iso
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (isSelected) ConfluoPrimary.copy(alpha = 0.16f) else Color.Transparent,
                                )
                                .clickable { onSelect(country) }
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = "${country.flag}  ${country.name}",
                                color = ConfluoTextPrimary,
                                fontSize = 14.sp,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = country.dialCode,
                                color = if (isSelected) ConfluoPrimary else ConfluoTextSecondary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Chiudi", color = ConfluoTextSecondary)
            }
        },
    )
}
