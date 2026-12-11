package it.farnararo.confluo.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import it.farnararo.confluo.R
import it.farnararo.confluo.model.PairingPayload
import it.farnararo.confluo.model.PairingUri
import it.farnararo.confluo.ui.theme.ConfluoBackground
import it.farnararo.confluo.ui.theme.ConfluoError
import it.farnararo.confluo.ui.theme.ConfluoPrimary
import it.farnararo.confluo.ui.theme.ConfluoSurface
import it.farnararo.confluo.ui.theme.ConfluoTextSecondary

@Composable
fun LoginScreen(
    isLoggingIn: Boolean,
    error: String?,
    onLogin: (homeserver: String, username: String, password: String) -> Unit,
    onLoginWithToken: (homeserver: String, loginToken: String) -> Unit = { _, _ -> },
    initialPairingUri: String? = null,
) {
    var homeserver by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var showHelpDialog by remember { mutableStateOf(false) }
    var showForgotPasswordDialog by remember { mutableStateOf(false) }
    var resetCommandCopied by remember { mutableStateOf(false) }
    var showPairDialog by remember { mutableStateOf(false) }
    var pairingInput by remember { mutableStateOf("") }
    var pairingFeedback by remember { mutableStateOf<String?>(null) }
    var pairingDialogError by remember { mutableStateOf<String?>(null) }
    // A confluo://pair link opened from outside the app (browser, other apps) must not log in
    // silently: anyone can craft one pointing at their own homeserver.
    var externalPairingToConfirm by remember { mutableStateOf<PairingPayload?>(null) }
    val context = LocalContext.current

    fun launchQrScanner() {
        pairingDialogError = null
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()
        val scanner = GmsBarcodeScanning.getClient(context, options)
        scanner.startScan()
            .addOnSuccessListener { barcode ->
                val raw = barcode.rawValue.orEmpty().trim()
                if (raw.isEmpty()) {
                    pairingDialogError = "QR vuoto o non leggibile."
                    return@addOnSuccessListener
                }
                PairingUri.parse(raw).onSuccess { payload ->
                    homeserver = payload.homeserver
                    username = payload.username
                    pairingDialogError = null
                    showPairDialog = false
                    val token = payload.loginToken
                    if (!token.isNullOrBlank()) {
                        pairingFeedback = "QR riconosciuto, accesso automatico in corso..."
                        onLoginWithToken(payload.homeserver, token)
                    } else {
                        pairingFeedback = "Server collegato dal QR! Inserisci la password per accedere."
                    }
                }.onFailure { err ->
                    pairingDialogError = err.message ?: "QR non valido (atteso link confluo://pair)."
                }
            }
            .addOnFailureListener { err ->
                pairingDialogError = "Scanner QR non disponibile (${err.localizedMessage ?: "usa il link manuale"})."
            }
    }

    LaunchedEffect(initialPairingUri) {
        val raw = initialPairingUri ?: return@LaunchedEffect
        PairingUri.parse(raw).onSuccess { payload ->
            homeserver = payload.homeserver
            username = payload.username
            val token = payload.loginToken
            if (!token.isNullOrBlank()) {
                pairingFeedback = "Link di pairing ricevuto: conferma l'accesso."
                externalPairingToConfirm = payload
            } else {
                pairingFeedback = "Server precompilato dal link di pairing. Inserisci la password per accedere."
            }
        }.onFailure { err ->
            pairingFeedback = err.message
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ConfluoBackground)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            color = ConfluoSurface,
            shape = RoundedCornerShape(20.dp),
            tonalElevation = 4.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(
                        painter = painterResource(id = R.drawable.confluo_logo),
                        contentDescription = "Logo Confluo",
                        modifier = Modifier.size(44.dp),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "Confluo",
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text = "Tutte le tue chat in un'unica app.",
                    fontSize = 14.sp,
                    color = ConfluoTextSecondary,
                )

                Spacer(modifier = Modifier.height(4.dp))

                OutlinedTextField(
                    value = homeserver,
                    onValueChange = { homeserver = it },
                    label = { Text("Server") },
                    placeholder = { Text("es. chat.tuodominio.it") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Next,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("Username") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null) },
                    trailingIcon = {
                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = null,
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (!isLoggingIn) onLogin(homeserver.trim(), username.trim(), password)
                        },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                if (error != null || pairingFeedback != null) {
                    Text(
                        text = error ?: pairingFeedback.orEmpty(),
                        color = if (error != null) ConfluoError else ConfluoPrimary,
                        fontSize = 13.sp,
                    )
                }

                Button(
                    onClick = { onLogin(homeserver.trim(), username.trim(), password) },
                    enabled = !isLoggingIn,
                    colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                ) {
                    if (isLoggingIn) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Text("Accedi", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    }
                }

                OutlinedButton(
                    onClick = {
                        pairingDialogError = null
                        showPairDialog = true
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Collega da Desktop (link / QR)", fontSize = 14.sp)
                }

                TextButton(
                    onClick = {
                        resetCommandCopied = false
                        showForgotPasswordDialog = true
                    },
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) {
                    Text(
                        text = "Password dimenticata?",
                        color = ConfluoPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }

                TextButton(
                    onClick = { showHelpDialog = true },
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) {
                    Text(
                        text = "Non hai ancora un server? Scopri come iniziare",
                        color = ConfluoTextSecondary,
                        fontSize = 13.sp,
                    )
                }
            }
        }
    }

    if (showPairDialog) {
        AlertDialog(
            onDismissRequest = { showPairDialog = false },
            containerColor = ConfluoSurface,
            title = {
                Text(
                    text = "Collega da Confluo Desktop",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { launchQrScanner() },
                        colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Default.QrCodeScanner,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Scansiona QR con fotocamera", fontWeight = FontWeight.SemiBold)
                    }
                    Text(
                        text = "Oppure incolla il link confluo://pair generato dal client desktop:",
                        color = ConfluoTextSecondary,
                        fontSize = 13.sp,
                    )
                    OutlinedTextField(
                        value = pairingInput,
                        onValueChange = { pairingInput = it },
                        label = { Text("Link confluo://pair") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (pairingDialogError != null) {
                        Text(
                            text = pairingDialogError.orEmpty(),
                            color = ConfluoError,
                            fontSize = 12.sp,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        PairingUri.parse(pairingInput).onSuccess { payload ->
                            homeserver = payload.homeserver
                            username = payload.username
                            pairingDialogError = null
                            showPairDialog = false
                            val token = payload.loginToken
                            if (!token.isNullOrBlank()) {
                                pairingFeedback = "Link applicato, accesso automatico in corso..."
                                onLoginWithToken(payload.homeserver, token)
                            } else {
                                pairingFeedback = "Server collegato! Inserisci la password per accedere."
                            }
                        }.onFailure { err ->
                            pairingDialogError = err.message ?: "Link di pairing non valido"
                        }
                    },
                ) {
                    Text("Applica", color = ConfluoPrimary, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showPairDialog = false }) {
                    Text("Annulla", color = ConfluoTextSecondary)
                }
            },
        )
    }

    externalPairingToConfirm?.let { payload ->
        AlertDialog(
            onDismissRequest = {
                externalPairingToConfirm = null
                pairingFeedback = "Accesso annullato. Server precompilato: inserisci la password."
            },
            containerColor = ConfluoSurface,
            title = {
                Text(
                    text = "Confermi l'accesso?",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Un link sta per collegare Confluo a questo account:",
                        color = ConfluoTextSecondary,
                        fontSize = 14.sp,
                    )
                    Text(
                        text = "${payload.username}\n${payload.homeserver}",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                    )
                    Text(
                        text = "Conferma solo se hai generato tu il link dal tuo Confluo Desktop. " +
                            "Se non lo riconosci, annulla: chi controlla quel server vedrebbe le chat che colleghi.",
                        color = ConfluoTextSecondary,
                        fontSize = 13.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        externalPairingToConfirm = null
                        val token = payload.loginToken
                        if (!token.isNullOrBlank()) {
                            pairingFeedback = "Accesso in corso..."
                            onLoginWithToken(payload.homeserver, token)
                        }
                    },
                ) {
                    Text("Accedi", color = ConfluoPrimary, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        externalPairingToConfirm = null
                        pairingFeedback = "Accesso annullato. Server precompilato: inserisci la password."
                    },
                ) {
                    Text("Annulla", color = ConfluoTextSecondary)
                }
            },
        )
    }

    if (showForgotPasswordDialog) {
        val resetCommand = buildResetPasswordManualCommand(username)
        AlertDialog(
            onDismissRequest = { showForgotPasswordDialog = false },
            containerColor = ConfluoSurface,
            title = {
                Text(
                    text = "Password dimenticata",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "La password del tuo account Matrix è gestita direttamente dal tuo server Confluo.",
                        color = ConfluoTextSecondary,
                        fontSize = 13.sp,
                    )
                    Text(
                        text = "1. Dal client Confluo Desktop (Linux, Windows o macOS) clicca \"Password dimenticata? Reimposta sul server…\" oppure genera un nuovo QR di pairing da Impostazioni → Collega telefono.",
                        color = ConfluoTextSecondary,
                        fontSize = 13.sp,
                    )
                    Text(
                        text = "2. Oppure esegui questo comando sul PC/server dove gira Confluo:",
                        color = ConfluoTextSecondary,
                        fontSize = 13.sp,
                    )
                    Surface(
                        color = ConfluoBackground,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = resetCommand,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Button(
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                clipboard?.setPrimaryClip(ClipData.newPlainText("Comando reset password", resetCommand))
                                resetCommandCopied = true
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = if (resetCommandCopied) "Copiato" else "Copia comando",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                showForgotPasswordDialog = false
                                pairingDialogError = null
                                showPairDialog = true
                            },
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text("Usa QR / Link", fontSize = 13.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showForgotPasswordDialog = false }) {
                    Text("Chiudi", color = ConfluoPrimary, fontWeight = FontWeight.SemiBold)
                }
            },
        )
    }

    if (showHelpDialog) {
        AlertDialog(
            onDismissRequest = { showHelpDialog = false },
            containerColor = ConfluoSurface,
            title = {
                Text(
                    text = "Come iniziare con Confluo",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "1. Configura il server dal tuo PC o NAS usando Confluo Desktop (Linux, macOS o Windows).",
                        color = ConfluoTextSecondary,
                        fontSize = 13.sp,
                    )
                    Text(
                        text = "2. Scegli l'accesso remoto: Confluo Relay (30 giorni gratis, poi €2,99/mese o €29/anno, nessuna VPN sul telefono), Tailscale gratuito o dominio proprio.",
                        color = ConfluoTextSecondary,
                        fontSize = 13.sp,
                    )
                    Text(
                        text = "3. Da Confluo Desktop apri Impostazioni → Collega telefono e scansiona/incolla il link confluo://pair qui.",
                        color = ConfluoTextSecondary,
                        fontSize = 13.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showHelpDialog = false }) {
                    Text("Ho capito", color = ConfluoPrimary, fontWeight = FontWeight.SemiBold)
                }
            },
        )
    }
}

internal fun buildResetPasswordManualCommand(username: String): String {
    val trimmed = username.trim()
    val userArg = trimmed.ifEmpty { "lorenzo" }
    val safeUser = if (userArg.all { it.code < 128 && (it.isLetterOrDigit() || it in "_-.@:") }) {
        userArg
    } else {
        "'" + userArg.replace("'", "'\"'\"'") + "'"
    }
    return "python3 backend/confluo_setup.py --reset-password --admin-user $safeUser"
}
