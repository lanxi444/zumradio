package com.narezany.zumradio

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.roundToInt

private val BgTop = Color(0xFF0B0F0A)
private val BgBottom = Color(0xFF1B2217)
private val Lcd = Color(0xFF8CF5A5)
private val Amber = Color(0xFFFFB84D)
private val TxRed = Color(0xFFFF5B47)

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            val context = LocalContext.current
            var granted by remember {
                mutableStateOf(
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                )
            }
            val launcher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { ok -> granted = ok }

            if (granted) {
                val engine = remember { RadioEngine(context) }
                DisposableEffect(engine) {
                    engine.start()
                    onDispose { engine.stop() }
                }
                RadioScreen(engine)
            } else {
                PermissionGate { launcher.launch(Manifest.permission.RECORD_AUDIO) }
            }
        }
    }
}

@Composable
private fun PermissionGate(onRequest: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(BgTop, BgBottom)))
            .systemBarsPadding()
            .padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "ЗУМ-РАЦИЯ",
            color = Lcd,
            fontFamily = FontFamily.Monospace,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 4.sp
        )
        Spacer(Modifier.height(14.dp))
        Text(
            "Для передачи голоса нужен доступ к микрофону.\nПриложение работает только в вашей Wi-Fi сети.",
            color = Color.White.copy(alpha = 0.75f),
            fontSize = 13.sp,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(22.dp))
        Button(
            onClick = onRequest,
            colors = ButtonDefaults.buttonColors(
                containerColor = Amber,
                contentColor = Color(0xFF1A1A12)
            )
        ) {
            Text("РАЗРЕШИТЬ", fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
        }
    }
}

@Composable
private fun RadioScreen(engine: RadioEngine) {
    var channel by remember { mutableStateOf(3) }
    var gain by remember { mutableStateOf(1.0f) }
    var noise by remember { mutableStateOf(0.18f) }
    var squelch by remember { mutableStateOf(0.03f) }
    var callsign by remember { mutableStateOf("РАЦИЯ-1") }
    var showSettings by remember { mutableStateOf(false) }
    var transmitting by remember { mutableStateOf(false) }
    var level by remember { mutableStateOf(0f) }
    var receiving by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf(LinkMode.WIFI) }
    var btState by remember { mutableStateOf("") }
    var btConnected by remember { mutableStateOf(0) }
    var showDevices by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val btPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) mode = LinkMode.BLUETOOTH
    }

    LaunchedEffect(engine) {
        engine.channel = channel
        while (true) {
            level = engine.level
            receiving = engine.receiving
            btState = engine.bluetooth.state
            btConnected = engine.bluetooth.connectedCount
            delay(120)
        }
    }

    LaunchedEffect(mode) { engine.setMode(mode) }

    if (showDevices) {
        BluetoothSheet(engine) { showDevices = false }
    }

    LaunchedEffect(gain, noise, squelch) {
        engine.micGain = gain
        engine.noiseLevel = noise
        engine.squelch = squelch
    }

    val stepChannel: (Int) -> Unit = { delta ->
        val next = ((channel - 1 + delta + RadioEngine.CHANNELS) % RadioEngine.CHANNELS) + 1
        channel = next
        engine.setChannel(next)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(BgTop, BgBottom)))
            .systemBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        TopBar(
            callsign = callsign,
            onCallsign = { callsign = it },
            showSettings = showSettings,
            onToggleSettings = { showSettings = !showSettings }
        )
        Spacer(Modifier.height(8.dp))
        ModeChips(
            mode = mode,
            onWifi = { mode = LinkMode.WIFI },
            onBluetooth = {
                if (btPermissionGranted(context)) {
                    mode = LinkMode.BLUETOOTH
                } else {
                    btPermLauncher.launch(btPermissions())
                }
            }
        )
        if (mode == LinkMode.BLUETOOTH) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (btConnected > 0) "Подключено: $btConnected" else btState,
                    color = if (btConnected > 0) Lcd else Lcd.copy(alpha = 0.5f),
                    fontSize = 10.sp,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    "УСТРОЙСТВА",
                    color = Amber,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    modifier = Modifier
                        .clickable { showDevices = true }
                        .padding(vertical = 6.dp, horizontal = 4.dp)
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        RadioDisplay(channel, receiving, transmitting, stepChannel)
        Spacer(Modifier.height(10.dp))
        if (showSettings) {
            SettingsPanel(
                gain = gain,
                onGain = { gain = it },
                noise = noise,
                onNoise = { noise = it },
                squelch = squelch,
                onSquelch = { squelch = it }
            )
        } else {
            SignalMeter(level, receiving)
        }
        Spacer(Modifier.weight(1f))
        PttButton(
            transmitting = transmitting,
            onPressChange = { on ->
                transmitting = on
                engine.setTransmitting(on)
            }
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = when {
                transmitting -> "ПЕРЕДАЧА В ЭФИР"
                receiving -> "ПРИЁМ СИГНАЛА"
                else -> "ЗАЖМИ И УДЕРЖИВАЙ"
            },
            color = if (transmitting) TxRed else Lcd.copy(alpha = 0.6f),
            fontSize = 12.sp,
            letterSpacing = 3.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (mode == LinkMode.BLUETOOTH)
                "Bluetooth · сначала сопрягите телефоны"
            else
                "Оба телефона в одной Wi-Fi сети · порт ${RadioEngine.PORT}",
            color = Color.White.copy(alpha = 0.25f),
            fontSize = 10.sp,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun TopBar(
    callsign: String,
    onCallsign: (String) -> Unit,
    showSettings: Boolean,
    onToggleSettings: () -> Unit
) {
    val toggle by rememberUpdatedState(onToggleSettings)

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                "ЗУМ-РАЦИЯ",
                color = Lcd,
                fontFamily = FontFamily.Monospace,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 3.sp
            )
            Text(
                "PTT · локальная сеть",
                color = Lcd.copy(alpha = 0.45f),
                fontSize = 10.sp,
                letterSpacing = 1.sp
            )
        }
        OutlinedTextField(
            value = callsign,
            onValueChange = { if (it.length <= 10) onCallsign(it) },
            singleLine = true,
            modifier = Modifier.width(116.dp),
            textStyle = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                color = Lcd
            ),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Lcd,
                unfocusedTextColor = Lcd,
                cursorColor = Lcd,
                focusedBorderColor = Lcd.copy(alpha = 0.5f),
                unfocusedBorderColor = Lcd.copy(alpha = 0.2f),
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent
            )
        )
        Spacer(Modifier.width(6.dp))
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(
                    if (showSettings) Lcd.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.05f)
                )
                .border(1.dp, Lcd.copy(alpha = 0.28f), RoundedCornerShape(12.dp))
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { toggle() })
                },
            contentAlignment = Alignment.Center
        ) {
            Text("⚙", color = Lcd, fontSize = 18.sp)
        }
    }
}

@Composable
private fun RadioDisplay(
    channel: Int,
    receiving: Boolean,
    transmitting: Boolean,
    onStep: (Int) -> Unit
) {
    val freq = 446.00625 + (channel - 1) * 0.0125
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xFF0C170E))
            .border(1.dp, Lcd.copy(alpha = 0.28f), RoundedCornerShape(20.dp))
            .padding(14.dp)
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    if (transmitting) "TX" else if (receiving) "RX" else "STBY",
                    color = when {
                        transmitting -> TxRed
                        receiving -> Lcd
                        else -> Lcd.copy(alpha = 0.4f)
                    },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp
                )
                Text(
                    "%.4f МГц".format(Locale.US, freq),
                    color = Lcd.copy(alpha = 0.55f),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp
                )
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                ChannelButton("–") { onStep(-1) }
                Column(
                    Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        "КАНАЛ",
                        color = Lcd.copy(alpha = 0.35f),
                        fontSize = 9.sp,
                        letterSpacing = 3.sp
                    )
                    Text(
                        "%02d".format(Locale.US, channel),
                        color = Lcd,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 54.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                ChannelButton("+") { onStep(1) }
            }
        }
    }
}

@Composable
private fun ChannelButton(label: String, onClick: () -> Unit) {
    val click by rememberUpdatedState(onClick)
    Box(
        modifier = Modifier
            .size(46.dp)
            .clip(CircleShape)
            .background(Lcd.copy(alpha = 0.08f))
            .border(1.dp, Lcd.copy(alpha = 0.25f), CircleShape)
            .pointerInput(Unit) {
                detectTapGestures(onTap = { click() })
            },
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = Lcd, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SignalMeter(level: Float, receiving: Boolean) {
    val target = if (receiving) level else 0.02f
    val anim by animateFloatAsState(target, tween(120), label = "signal")

    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            for (i in 0 until 16) {
                val threshold = (i + 1) / 16f
                val active = anim >= threshold - 0.03f
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(0.2f + 0.8f * (i + 1) / 16f)
                        .clip(RoundedCornerShape(3.dp))
                        .background(if (active) Lcd else Lcd.copy(alpha = 0.1f))
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                if (receiving) "СИГНАЛ ЕСТЬ" else "ШУМОПОДАВИТЕЛЬ ЗАКРЫТ",
                color = Lcd.copy(alpha = 0.35f),
                fontSize = 9.sp,
                letterSpacing = 1.sp
            )
            Text(
                "${(anim * 100).roundToInt()}%",
                color = Lcd.copy(alpha = 0.35f),
                fontSize = 9.sp
            )
        }
    }
}

@Composable
private fun SettingsPanel(
    gain: Float,
    onGain: (Float) -> Unit,
    noise: Float,
    onNoise: (Float) -> Unit,
    squelch: Float,
    onSquelch: (Float) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.04f))
            .border(1.dp, Lcd.copy(alpha = 0.12f), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        SettingSlider("Усиление микрофона", gain, 0.2f..2.5f, onGain)
        SettingSlider("Помехи в эфир", noise, 0f..0.8f, onNoise)
        SettingSlider("Порог шумоподавителя", squelch, 0.005f..0.15f, onSquelch)
        Text(
            "Настройки действуют только на этом телефоне",
            color = Lcd.copy(alpha = 0.35f),
            fontSize = 10.sp
        )
    }
}

@Composable
private fun SettingSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, color = Lcd.copy(alpha = 0.75f), fontSize = 11.sp)
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = Amber,
                activeTrackColor = Amber,
                inactiveTrackColor = Amber.copy(alpha = 0.18f)
            )
        )
    }
}

@Composable
private fun PttButton(transmitting: Boolean, onPressChange: (Boolean) -> Unit) {
    val haptic = LocalHapticFeedback.current
    val press by rememberUpdatedState(onPressChange)

    val scale by animateFloatAsState(
        if (transmitting) 1.05f else 1f,
        spring(dampingRatio = 0.5f),
        label = "pttScale"
    )
    val glow = rememberInfiniteTransition(label = "glow")
    val pulse by glow.animateFloat(
        0.2f,
        0.75f,
        infiniteRepeatable(tween(800), RepeatMode.Reverse),
        label = "pulse"
    )

    Box(Modifier.size(230.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(230.dp)
                .clip(CircleShape)
                .background(
                    if (transmitting) TxRed.copy(alpha = pulse * 0.25f)
                    else Lcd.copy(alpha = 0.05f)
                )
        )
        Box(
            modifier = Modifier
                .size(186.dp)
                .scale(scale)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        listOf(
                            if (transmitting) Color(0xFFB72A1B) else Color(0xFF25311F),
                            Color(0xFF11150E)
                        )
                    )
                )
                .border(
                    2.dp,
                    if (transmitting) TxRed else Lcd.copy(alpha = 0.45f),
                    CircleShape
                )
                .pointerInput(Unit) {
                    detectTapGestures(onPress = {
                        press(true)
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        try {
                            awaitRelease()
                        } finally {
                            press(false)
                        }
                    })
                },
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "PTT",
                    color = if (transmitting) Color.White else Lcd,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp
                )
                Text(
                    if (transmitting) "В ЭФИРЕ" else "УДЕРЖИВАТЬ",
                    color = (if (transmitting) Color.White else Lcd).copy(alpha = 0.65f),
                    fontSize = 10.sp,
                    letterSpacing = 2.sp
                )
            }
        }
    }
}

// ---------------------------------------------------------------- Bluetooth UI

private fun btPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN
        )
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

private fun btPermissionGranted(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.BLUETOOTH_CONNECT
    ) == PackageManager.PERMISSION_GRANTED
}

@Composable
private fun ModeChips(
    mode: LinkMode,
    onWifi: () -> Unit,
    onBluetooth: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ModeChip("WI-FI", mode == LinkMode.WIFI, Modifier.weight(1f), onWifi)
        ModeChip("BLUETOOTH", mode == LinkMode.BLUETOOTH, Modifier.weight(1f), onBluetooth)
    }
}

@Composable
private fun ModeChip(
    label: String,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val click by rememberUpdatedState(onClick)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (selected) Lcd.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.04f)
            )
            .border(
                1.dp,
                if (selected) Lcd.copy(alpha = 0.5f) else Lcd.copy(alpha = 0.12f),
                RoundedCornerShape(10.dp)
            )
            .clickable { click() }
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = if (selected) Lcd else Lcd.copy(alpha = 0.4f),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.sp
        )
    }
}

@Composable
private fun BluetoothSheet(engine: RadioEngine, onClose: () -> Unit) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(engine.bluetooth.isEnabled()) }
    var discovering by remember { mutableStateOf(engine.bluetooth.discovering) }
    var state by remember { mutableStateOf(engine.bluetooth.state) }
    var devices by remember { mutableStateOf(engine.bluetooth.devices()) }

    val enableLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { }

    val locationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    LaunchedEffect(Unit) {
        while (true) {
            enabled = engine.bluetooth.isEnabled()
            discovering = engine.bluetooth.discovering
            state = engine.bluetooth.state
            devices = engine.bluetooth.devices()
            delay(700)
        }
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Color(0xF20B0F0A))
                .systemBarsPadding()
                .padding(18.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "BLUETOOTH",
                        color = Lcd,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 3.sp
                    )
                    Text(
                        "Сопрягите телефоны в настройках Bluetooth, затем нажмите на устройство",
                        color = Lcd.copy(alpha = 0.45f),
                        fontSize = 10.sp
                    )
                }
                Text(
                    "ЗАКРЫТЬ",
                    color = Amber,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clickable { onClose() }
                        .padding(8.dp)
                )
            }

            Spacer(Modifier.height(12.dp))

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!enabled) {
                    Button(
                        onClick = {
                            try {
                                enableLauncher.launch(
                                    Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
                                )
                            } catch (_: Exception) {
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Amber,
                            contentColor = Color(0xFF1A1A12)
                        )
                    ) {
                        Text("ВКЛЮЧИТЬ BT", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                } else {
                    Button(
                        onClick = {
                            val canDiscover = btPermissionGranted(context) &&
                                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ||
                                            ContextCompat.checkSelfPermission(
                                                context,
                                                Manifest.permission.ACCESS_FINE_LOCATION
                                            ) == PackageManager.PERMISSION_GRANTED)
                            if (canDiscover) {
                                engine.bluetooth.discover()
                            } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                                locationLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Amber,
                            contentColor = Color(0xFF1A1A12)
                        )
                    ) {
                        Text(
                            if (discovering) "ПОИСК..." else "НАЙТИ",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Button(
                        onClick = { engine.bluetooth.disconnectAll() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.White.copy(alpha = 0.12f),
                            contentColor = Lcd
                        )
                    ) {
                        Text("ОТКЛЮЧИТЬ", fontSize = 11.sp)
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Text(state, color = Lcd.copy(alpha = 0.6f), fontSize = 11.sp)
            Spacer(Modifier.height(8.dp))

            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
            ) {
                if (devices.isEmpty()) {
                    Text(
                        "Нет устройств. Включите поиск или сопрягите телефоны в настройках Bluetooth.",
                        color = Lcd.copy(alpha = 0.4f),
                        fontSize = 11.sp
                    )
                }
                devices.forEach { device ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (device.bonded) {
                                    engine.bluetooth.connect(device.address)
                                } else {
                                    engine.bluetooth.bond(device.address)
                                }
                            }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(device.name, color = Lcd, fontSize = 14.sp)
                            Text(
                                device.address,
                                color = Lcd.copy(alpha = 0.4f),
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        Text(
                            if (device.bonded) "ПОДКЛЮЧИТЬ" else "СОПРЯЧЬ",
                            color = Amber,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
