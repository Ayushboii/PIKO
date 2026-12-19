package moe.rukamori.archivetune.ui.access

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.rukamori.archivetune.access.RedeemAccessCheck
import moe.rukamori.archivetune.access.RedeemAccessManager
import moe.rukamori.archivetune.access.RedeemResult
import android.content.Context
import kotlinx.coroutines.Dispatchers

private sealed interface GateState {
    data object Checking : GateState
    data object Locked : GateState
    data object Expired : GateState
    data object LegacyInstall : GateState
    data class Active(val expiresAt: Long, val parentName: String) : GateState
}

@Composable
fun RedeemAccessGateHost(
    context: Context,
    isReady: Boolean,
    showAfterSplash: Boolean,
    content: @Composable () -> Unit,
) {
    var state by remember(context) { mutableStateOf<GateState>(GateState.Checking) }
    var message by remember { mutableStateOf("") }
    var isRedeeming by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    suspend fun refreshAccess() {
        state = toGateState(withContext(Dispatchers.IO) { RedeemAccessManager.check(context) })
    }

    LaunchedEffect(isReady, context) {
        if (isReady) refreshAccess()
    }

    DisposableEffect(lifecycleOwner, isReady) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && isReady && state !is GateState.Checking) {
                coroutineScope.launch { refreshAccess() }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val activeState = state as? GateState.Active
    LaunchedEffect(activeState?.expiresAt) {
        val expiresAt = activeState?.expiresAt ?: return@LaunchedEffect
        delay((expiresAt - System.currentTimeMillis()).coerceAtLeast(0L))
        state = GateState.Expired
    }

    val blocked = isReady && state !is GateState.Active && state !is GateState.LegacyInstall
    val showGate = blocked && showAfterSplash
    BackHandler(enabled = showGate) {}

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .then(if (showGate) Modifier.blur(18.dp) else Modifier),
        ) {
            content()
        }

        if (showGate) {
            RedeemGateCard(
                expired = state is GateState.Expired,
                checking = state is GateState.Checking,
                codeMessage = message,
                isRedeeming = isRedeeming,
                onCodeMessageChange = { message = it },
                onRedeem = { code ->
                    if (!isRedeeming) {
                        coroutineScope.launch {
                            isRedeeming = true
                            message = "Checking code…"
                            when (val result = RedeemAccessManager.redeem(context, code)) {
                                is RedeemResult.Success -> {
                                    state = GateState.Active(result.expiresAt, result.parentName)
                                    message = ""
                                }
                                RedeemResult.Invalid -> message = "That code is invalid or inactive. Check it and try again."
                                RedeemResult.AlreadyUsed -> message = "This code was already redeemed on this device."
                                RedeemResult.NetworkError -> message = "Connect to the internet to verify your code, then try again."
                            }
                            isRedeeming = false
                        }
                    }
                },
            )
        }
    }
}

private fun toGateState(check: RedeemAccessCheck): GateState =
    when (check) {
        RedeemAccessCheck.LegacyInstall -> GateState.LegacyInstall
        RedeemAccessCheck.NoCode -> GateState.Locked
        RedeemAccessCheck.Expired -> GateState.Expired
        is RedeemAccessCheck.Active -> GateState.Active(check.expiresAt, check.parentName)
    }

@Composable
private fun RedeemGateCard(
    expired: Boolean,
    checking: Boolean,
    codeMessage: String,
    isRedeeming: Boolean,
    onCodeMessageChange: (String) -> Unit,
    onRedeem: (String) -> Unit,
) {
    var code by remember { mutableStateOf("") }
    val uriHandler = LocalUriHandler.current

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.58f))
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Surface(
                modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth(),
                shape = RoundedCornerShape(30.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.97f),
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.62f)),
                tonalElevation = 8.dp,
                shadowElevation = 18.dp,
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 26.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    when {
                        checking -> {
                            CircularProgressIndicator()
                            Spacer(Modifier.height(18.dp))
                            Text("Checking your access…", style = MaterialTheme.typography.titleMedium)
                        }
                        expired -> {
                            Text(
                                "OH NO!",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                "IT SEEMS LIKE YOUR SUBSCRIPTION IS OVER\nCONTACT ADMIN! TO RESTART YOUR SERVICES",
                                style = MaterialTheme.typography.titleMedium,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(14.dp))
                            FilledTonalButton(
                                onClick = { runCatching { uriHandler.openUri("https://t.me/FyAyush") } },
                            ) {
                                androidx.compose.material3.Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("@FyAyush")
                            }
                            Spacer(Modifier.height(14.dp))
                            Text("Have a new code? Enter it below.", style = MaterialTheme.typography.bodyMedium)
                        }
                        else -> {
                            Text(
                                "ENTER THE REDEEM CODE TO USE THE APP EFFECIANTLY",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Enter your 12-character access code",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                textAlign = TextAlign.Center,
                            )
                        }
                    }

                    if (!checking) {
                        Spacer(Modifier.height(22.dp))
                        RedeemCodeInput(
                            value = code,
                            onValueChange = {
                                code = it
                                onCodeMessageChange("")
                            },
                            onSubmit = { onRedeem(code) },
                        )
                        Spacer(Modifier.height(18.dp))
                        Button(
                            onClick = { onRedeem(code) },
                            enabled = !isRedeeming && code.length == 12,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (isRedeeming) {
                                CircularProgressIndicator(
                                    modifier = Modifier.height(20.dp).width(20.dp),
                                    strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.width(10.dp))
                            }
                            Text(if (isRedeeming) "Verifying…" else "Redeem code")
                        }
                        if (codeMessage.isNotBlank()) {
                            Spacer(Modifier.height(12.dp))
                            Text(
                                codeMessage,
                                color = if (codeMessage.startsWith("Checking")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RedeemCodeInput(
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    val boxColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)
    val borderColor = MaterialTheme.colorScheme.outlineVariant

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clickable { focusRequester.requestFocus() },
        contentAlignment = Alignment.Center,
    ) {
        val boxWidth = ((maxWidth - 60.dp) / 12f).coerceIn(16.dp, 22.dp)
        BasicTextField(
            value = value,
            onValueChange = { typed ->
                onValueChange(typed.filter(Char::isLetterOrDigit).uppercase().take(12))
            },
            modifier = Modifier.fillMaxSize().focusRequester(focusRequester),
            textStyle = TextStyle(color = Color.Transparent, fontSize = 18.sp),
            cursorBrush = SolidColor(Color.Transparent),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                keyboardType = KeyboardType.Ascii,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { onSubmit() }),
            singleLine = true,
            decorationBox = { innerTextField ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        for (group in 0 until 3) {
                            if (group > 0) {
                                Text("-", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 17.sp)
                            }
                            for (position in 0 until 4) {
                                val index = group * 4 + position
                                Surface(
                                    modifier = Modifier.width(boxWidth).height(46.dp),
                                    shape = RoundedCornerShape(9.dp),
                                    color = boxColor,
                                    border = BorderStroke(
                                        1.dp,
                                        if (index == value.length) MaterialTheme.colorScheme.primary else borderColor,
                                    ),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            value.getOrNull(index)?.toString().orEmpty(),
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Box(Modifier.fillMaxSize().alpha(0.01f)) { innerTextField() }
                }
            },
        )
    }
}
