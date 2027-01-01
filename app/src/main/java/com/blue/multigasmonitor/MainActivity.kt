package com.blue.multigasmonitor

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {

    // onCreate에서 이미 연결을 한 번 시작하므로, 앱을 막 실행했을 때 onResume이 곧바로
    // 또 호출되면서 중복으로 재연결하지 않도록 첫 onResume은 건너뜁니다.
    private var isFirstResume = true

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // 알림 권한이 거부돼도 서비스 자체는 동작합니다(상태 알림만 안 보일 뿐).
            startMqttService()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startMqttService()
        }

        setContent {
            MaterialTheme {
                MultiGasMonitorScreen(
                    onSettingsSaved = { startMqttService() } // 설정 변경 후 서비스 재연결
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (isFirstResume) {
            isFirstResume = false
            return
        }
        // 화면이 꺼졌다 켜지거나(잠금화면 등) 다른 앱에 갔다가 돌아올 때, OS가 화면이
        // 꺼져 있는 동안 백그라운드 네트워크를 끊어버렸는데도 MQTT 클라이언트 라이브러리는
        // 그걸 모르고 "연결됨" 상태로 남아있는 경우가 있습니다. 이러면 값이 안 들어와서
        // 30초 후 전부 "--"로 표시되는데, 사용자가 설정 화면에서 "저장 & 재연결"을 눌러야만
        // 복구되는 문제가 있었습니다. 그래서 화면(앱)이 다시 보일 때마다 자동으로 재연결을
        // 시도해서, 사용자가 직접 재연결하지 않아도 되게 합니다.
        startMqttService()
    }

    private fun startMqttService() {
        val intent = Intent(this, MqttForegroundService::class.java)
        ContextCompat.startForegroundService(this, intent)
    }
}

private val CHANNELS = listOf("1", "2", "3")

// (2026-12-31) TEMP는 채널별로 구분할 필요가 없어져서(보드 전체에 센서 하나) TYPES에서
// 빼고, 화면 위쪽에 CombinedTempBanner로 딱 하나만 표시하도록 바꿨습니다. 채널별 박스
// 안에는 이제 NH3/H2S 두 개만 남습니다.
private val TYPES = listOf("NH3", "H2S")

// OUT1/2/3 버튼을 눌렀을 때 줄 진동 길이. Compose의 HapticFeedbackType은 기기가 정한
// 고정된(아주 짧은) 길이만 낼 수 있어서, 원하는 만큼 길게 주려고 Vibrator를 직접 씁니다.
private const val OUTPUT_BUTTON_VIBRATION_MS = 150L

private fun vibrate(context: Context, durationMs: Long = OUTPUT_BUTTON_VIBRATION_MS) {
    val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
        manager.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    }
    vibrator.vibrate(VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MultiGasMonitorScreen(onSettingsSaved: () -> Unit) {
    var showSettings by remember { mutableStateOf(false) }

    val context = LocalContext.current
    // (2027-01-02 추가) 설정에서 입력한 돈사 이름. SharedPreferences라 값이 바뀌어도
    // 자동으로 다시 그려지지 않아서, 설정 저장 직후에 onSave에서 한 번 더 읽어옵니다.
    var farmName by remember { mutableStateOf(PrefsManager(context).farmName) }

    val readings by MqttRepository.readings.collectAsState()
    val connectionState by MqttRepository.connectionState.collectAsState()
    val deviceOnline by MqttRepository.deviceOnline.collectAsState()
    val outputStates by MqttRepository.outputStates.collectAsState()

    // 1초마다 갱신되는 "현재 시각" — 값이 오래됐는지(=보드가 멈췄는지) 판단하는 데 씀
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(1000)
            now = System.currentTimeMillis()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Multi Gas Monitor") },
                actions = {
                    ConnectionDot(connectionState)
                    Spacer(Modifier.width(12.dp))
                    TextButton(onClick = { showSettings = true }) {
                        Text("설정")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            FarmNameBanner(farmName = farmName)
            DeviceStatusBanner(deviceOnline = deviceOnline)
            CombinedTempBanner(readings = readings, now = now)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CHANNELS.forEach { ch ->
                    ChannelColumn(
                        channel = ch,
                        readings = readings,
                        now = now,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // OUT1/OUT2/OUT3: 버튼 표시 상태는 "prefix/outN/state"로 받은 실제 값을 그대로
            // 보여줍니다(눌렀을 때 화면이 바로 바뀌는 게 아니라, ESP32가 상태를 확인해주고
            // 발행해줘야 바뀝니다) — 그래야 폰에서 눌러도, ESP32 LCD를 직접 터치해도
            // 양쪽이 항상 같은 값을 보게 됩니다.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (i in 1..3) {
                    OutButton(
                        outIndex = i,
                        isOn = outputStates[i] ?: false,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    if (showSettings) {
        SettingsDialog(
            onDismiss = { showSettings = false },
            onSave = {
                showSettings = false
                farmName = PrefsManager(context).farmName
                onSettingsSaved()
            }
        )
    }
}

@Composable
private fun ConnectionDot(state: ConnectionState) {
    val color = when (state) {
        ConnectionState.CONNECTED -> Color(0xFF2E7D32)
        ConnectionState.CONNECTING -> Color(0xFFF9A825)
        ConnectionState.ERROR -> Color(0xFFC62828)
        ConnectionState.DISCONNECTED -> Color(0xFF9E9E9E)
    }
    Box(
        modifier = Modifier
            .size(10.dp)
            .background(color, shape = RoundedCornerShape(50))
    )
}

/**
 * 보드가 "prefix/board"에 online/offline(LWT)을 발행하도록 펌웨어를 고친 경우에만 의미 있는 배너.
 * 아직 펌웨어에 그 기능이 없으면(deviceOnline == null) 아무것도 표시하지 않습니다.
 * ("prefix/status"는 기존 JSON 상태 토픽이라 겹치지 않게 이름을 다르게 씀)
 */
@Composable
private fun DeviceStatusBanner(deviceOnline: Boolean?) {
    if (deviceOnline == null) return

    val (bg, text) = if (deviceOnline) {
        Color(0xFFE8F5E9) to "보드 상태: 온라인"
    } else {
        Color(0xFFFFEBEE) to "보드 상태: 오프라인 (전원/네트워크 확인 필요)"
    }
    val textColor = if (deviceOnline) Color(0xFF2E7D32) else Color(0xFFC62828)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(bg)
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Text(text = text, fontSize = 13.sp, color = textColor, fontWeight = FontWeight.Bold)
    }
}

/**
 * (2027-01-02 추가, 2027-01-03 위치 이동) 설정에서 입력한 돈사(축사) 이름을
 * 맨 위 타이틀("Multi Gas Monitor") 바로 아래에 보여줍니다. 아래 내용(보드 상태,
 * 온도 등)과 붙어 보이지 않도록 회색 밑줄을 그어서 구분했습니다.
 * 입력 안 했으면(빈 문자열이면) 화면에 아무것도 표시하지 않습니다.
 */
@Composable
private fun FarmNameBanner(farmName: String) {
    if (farmName.isBlank()) return

    Column {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .background(Color(0xFF9E9E9E))
        )
        Text(
            text = farmName,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            color = Color(0xFF222222),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .background(Color(0xFF9E9E9E))
        )
    }
}

/**
 * (2026-12-31 추가) 온도는 더 이상 채널별로 구분하지 않고 보드 전체에 하나만 표시합니다.
 * CH1/TEMP -> CH2/TEMP -> CH3/TEMP 순서로 "아직 stale이 아닌(최근에 값이 온)" 첫 번째
 * 값을 찾아서 보여줍니다 - 어느 채널이 실제로 값을 보내고 있든 상관없이 하나만 뜨게 됩니다.
 * 셋 다 stale/누락이면 "--"로 표시합니다.
 */
@Composable
private fun CombinedTempBanner(readings: Map<String, GasReading>, now: Long) {
    val reading = CHANNELS.firstNotNullOfOrNull { ch ->
        val r = readings["CH$ch/TEMP"]
        if (r != null && !MqttRepository.isStale(r, now)) r else null
    }
    val displayValue = reading?.displayValue ?: "--"
    val isError = reading?.isError == true
    // (2027-01-01) 실제 숫자가 있을 때만 단위(°C)를 붙입니다 - "--"나 "Err" 뒤에
    // 단위가 붙으면("--°C") 어색해서 그 경우엔 단위 없이 그대로 보여줍니다.
    val valueText = if (reading != null && !isError) "$displayValue°C" else displayValue

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .border(2.dp, Color.Black, RoundedCornerShape(6.dp))
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // (2027-01-01) "TEMP" -> "온도:"로 바꾸고, 라벨도 숫자값이랑 같은 24sp로
        // 맞춰서 글자 크기 차이가 안 나게 하고, 전체를 굵은(2dp) 테두리 박스로
        // 감쌌습니다. 단위는 실제 도(°) 기호를 써서 "22.4°C"처럼 표시합니다.
        Text(text = "온도:", fontSize = 24.sp, color = Color(0xFF444444), fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(10.dp))
        Text(
            text = valueText,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            color = when {
                reading == null -> Color(0xFFBDBDBD)
                isError -> Color(0xFFC62828)
                else -> Color(0xFF111111)
            }
        )
    }
}

/**
 * 채널 1개(CH1/CH2/CH3) 컬럼: 위에 "CH1" 같은 공통 제목, 그 아래 검은 테두리 박스 안에
 * NH3/H2S 값이 세로로 쌓입니다. 예전처럼 각 값 라벨에 "CH1/"을 반복하지 않습니다.
 * (2026-12-31) TEMP는 채널별 박스에서 빠지고 화면 위쪽 CombinedTempBanner로 옮겼습니다.
 */
@Composable
private fun ChannelColumn(
    channel: String,
    readings: Map<String, GasReading>,
    now: Long,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        Text(
            text = "CH$channel",
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(4.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, Color.Black, RoundedCornerShape(4.dp))
                .padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TYPES.forEach { type ->
                val reading = readings["CH$channel/$type"]
                val stale = MqttRepository.isStale(reading, now)
                GasSubCell(label = type, reading = reading, isStale = stale)
            }
        }
    }
}

/** 채널 컬럼 안에 들어가는 값 하나(NH3/H2S)짜리 작은 카드 */
@Composable
private fun GasSubCell(label: String, reading: GasReading?, isStale: Boolean) {
    val displayValue = if (isStale) "--" else (reading?.displayValue ?: "--")
    val isError = !isStale && reading?.isError == true

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, Color(0xFFDDDDDD), RoundedCornerShape(4.dp))
            .background(Color.White)
            .padding(8.dp)
    ) {
        Text(text = label, fontSize = 13.sp, color = Color(0xFF444444))
        Text(
            text = displayValue,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            color = when {
                isStale -> Color(0xFFBDBDBD)
                isError -> Color(0xFFC62828)
                else -> Color(0xFF111111)
            },
            modifier = Modifier.padding(top = 2.dp)
        )
    }
}

/**
 * OUT1/OUT2/OUT3 버튼. 누를 때마다 ON/OFF를 토글하면서 그 상태를 MQTT로 발행합니다.
 * 색상은 펌웨어 LCD의 OUT 버튼과 맞췄습니다(OFF=남색, ON=초록).
 */
@Composable
private fun OutButton(outIndex: Int, isOn: Boolean, modifier: Modifier = Modifier) {
    val bg = if (isOn) Color(0xFF00A843) else Color(0xFF2A2F63)
    val context = LocalContext.current

    Box(
        modifier = modifier
            .height(52.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .border(1.dp, Color.White, RoundedCornerShape(6.dp))
            .clickable {
                // 누르는 순간 바로 진동을 줘서 눌렸다는 걸 즉시 느끼게 하고,
                // 현재 알고 있는 상태의 반대값을 "명령"으로만 보냅니다. 실제로 화면
                // 색이 바뀌는 건 ESP32가 "prefix/outN/state"로 확인 응답을 보내줄
                // 때입니다(그래야 ESP32 LCD에서 직접 눌렀을 때도 똑같은 방식으로 동기화됨).
                vibrate(context)
                MqttRepository.publishOutput(outIndex, !isOn)
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "OUT$outIndex",
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = 16.sp
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsDialog(onDismiss: () -> Unit, onSave: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { PrefsManager(context) }

    var host by remember { mutableStateOf(prefs.host) }
    var port by remember { mutableStateOf(prefs.port.toString()) }
    var username by remember { mutableStateOf(prefs.username) }
    var password by remember { mutableStateOf(prefs.password) }
    var topicPrefix by remember { mutableStateOf(prefs.topicPrefix) }
    var useTls by remember { mutableStateOf(prefs.useTls) }
    var farmName by remember { mutableStateOf(prefs.farmName) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("MQTT 브로커 설정") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = farmName, onValueChange = { farmName = it },
                    label = { Text("돈사 이름 (화면 상단에 표시, 없으면 비워둠)") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = host, onValueChange = { host = it },
                    label = { Text("브로커 주소 (예: broker.example.com)") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = port, onValueChange = { port = it.filter(Char::isDigit) },
                    label = { Text("포트 (예: 1883, TLS면 8883)") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = username, onValueChange = { username = it },
                    label = { Text("사용자명 (없으면 비워둠)") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = password, onValueChange = { password = it },
                    label = { Text("비밀번호") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = topicPrefix, onValueChange = { topicPrefix = it },
                    label = { Text("토픽 prefix (예: gas → gas/1/NH3 형태 구독)") },
                    singleLine = true
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Checkbox(checked = useTls, onCheckedChange = { useTls = it })
                    Text("TLS(SSL) 사용")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                prefs.host = host.trim()
                prefs.port = port.toIntOrNull() ?: 1883
                prefs.username = username.trim()
                prefs.password = password
                prefs.topicPrefix = topicPrefix.trim().ifBlank { "gas" }
                prefs.useTls = useTls
                prefs.farmName = farmName.trim()
                onSave()
            }) { Text("저장 & 재연결") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("취소") }
        }
    )
}
