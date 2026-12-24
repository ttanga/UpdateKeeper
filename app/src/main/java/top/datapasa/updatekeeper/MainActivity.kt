package top.datapasa.updatekeeper

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import rikka.shizuku.Shizuku

private data class KeeperState(
    val packages: Map<String, String> = emptyMap(),
    val ota: String = "unknown",
    val sessions: String = "Не проверено",
    val reason: String = "Не определена"
)

private data class PackageOption(val title: String, val packageId: String)

private val PACKAGE_OPTIONS = listOf(
    PackageOption("Google Play Store", "com.android.vending"),
    PackageOption("Factory OTA", "com.google.android.factoryota"),
    PackageOption("Samsung FOTA Agent", "com.wssyncmldm"),
    PackageOption("Samsung Software Update Agent", "com.sec.android.soagent")
)

class MainActivity : ComponentActivity() {

    private var state by mutableStateOf(KeeperState())
    private var connectionText by mutableStateOf("Проверяем Shizuku…")
    private var connected by mutableStateOf(false)
    private var busy by mutableStateOf(false)
    private var message by mutableStateOf("")
    private var confirmation by mutableStateOf<String?>(null)
    private var privileged: IControlService? = null
    private var binding = false

    private val savedState by lazy { getSharedPreferences("updatekeeper", MODE_PRIVATE) }

    private val serviceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(packageName, PrivilegedService::class.java.name))
            .daemon(false)
            .processNameSuffix("updatekeeper")
            .version(3)
            .debuggable(false)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            binding = false
            privileged = IControlService.Stub.asInterface(binder)
            connected = true
            connectionText = "Shizuku подключён"
            refresh()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            disconnected("Соединение с Shizuku потеряно")
        }
    }

    private val binderReceived = Shizuku.OnBinderReceivedListener { checkConnection(false) }
    private val binderDead = Shizuku.OnBinderDeadListener {
        disconnected("Shizuku остановлен. Запусти его снова.")
    }
    private val permissionListener = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == 701) {
            if (result == PackageManager.PERMISSION_GRANTED) checkConnection(false)
            else connectionText = "Разрешение Shizuku не выдано"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Shizuku.addBinderReceivedListenerSticky(binderReceived)
        Shizuku.addBinderDeadListener(binderDead)
        Shizuku.addRequestPermissionResultListener(permissionListener)
        setContent {
            MaterialTheme {
                KeeperContent(
                    state = state,
                    connection = connectionText,
                    connected = connected,
                    busy = busy,
                    message = message,
                    hasSnapshot = savedState.contains("pre_restrict_snapshot"),
                    confirmation = confirmation,
                    onConnect = { checkConnection(true) },
                    onRefresh = { refresh() },
                    onAction = { perform(it) },
                    onAsk = { confirmation = it },
                    onDismiss = { confirmation = null },
                    onConfirm = {
                        val action = confirmation
                        confirmation = null
                        if (action != null) perform(action)
                    }
                )
            }
        }
        checkConnection(false)
    }

    override fun onResume() {
        super.onResume()
        checkConnection(false)
    }

    private fun disconnected(reason: String) {
        privileged = null
        connected = false
        binding = false
        connectionText = reason
        state = KeeperState()
    }

    private fun checkConnection(requestPermission: Boolean) {
        try {
            if (!Shizuku.pingBinder()) {
                disconnected("Shizuku не запущен. Запусти Shizuku на телефоне.")
                return
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                connectionText = "Разреши UpdateKeeper доступ в Shizuku"
                if (requestPermission && !Shizuku.shouldShowRequestPermissionRationale()) {
                    Shizuku.requestPermission(701)
                }
                return
            }
            if (privileged != null) {
                refresh()
                return
            }
            if (!binding) {
                binding = true
                connectionText = "Подключаем привилегированную службу…"
                Shizuku.bindUserService(serviceArgs, serviceConnection)
            }
        } catch (e: Exception) {
            disconnected("Ошибка Shizuku: " + (e.message ?: "неизвестно"))
        }
    }

    private fun refresh() = execute("read")

    private fun perform(action: String) {
        val service = privileged ?: run {
            checkConnection(true)
            return
        }
        if (busy) return
        busy = true
        message = ""
        lifecycleScope.launch {
            try {
                var actualAction = action
                if (action == "restrict" && !savedState.contains("pre_restrict_snapshot")) {
                    val before = withContext(Dispatchers.IO) { service.execute("read") }
                    val snapshot = JSONObject(before)
                    if (snapshot.has("packages") && snapshot.has("ota")) {
                        savedState.edit().putString("pre_restrict_snapshot", snapshot.toString()).apply()
                    }
                }
                if (action == "restore_saved") {
                    val snapshot = savedState.getString("pre_restrict_snapshot", null)
                    if (snapshot.isNullOrBlank()) {
                        throw IllegalStateException("Нет сохранённого состояния до ограничения обновлений")
                    }
                    actualAction = "restore|$snapshot"
                }
                val raw = withContext(Dispatchers.IO) { service.execute(actualAction) }
                consumeResult(raw)
                val result = JSONObject(raw)
                val error = result.optString("error", "")
                if (error.isNotEmpty()) {
                    message = "Не все операции выполнены: $error"
                } else {
                    when (action) {
                        "read" -> message = ""
                        "restore_saved" -> {
                            savedState.edit().remove("pre_restrict_snapshot").apply()
                            message = "Предыдущее состояние восстановлено и проверено"
                        }
                        "restrict" -> message = "Поддерживаемые компоненты отключены; OTA запрещено"
                        "defaults" -> message = "Системные значения по умолчанию восстановлены"
                        else -> message = "Изменение применено и проверено"
                    }
                }
            } catch (e: Exception) {
                message = "Ошибка операции: " + (e.message ?: "нет соединения")
                if (!Shizuku.pingBinder()) disconnected("Shizuku остановлен")
            } finally {
                busy = false
            }
        }
    }

    private fun execute(action: String) {
        val service = privileged ?: return
        if (busy) return
        busy = true
        lifecycleScope.launch {
            try {
                val raw = withContext(Dispatchers.IO) { service.execute(action) }
                consumeResult(raw)
                val error = JSONObject(raw).optString("error", "")
                if (error.isNotEmpty()) message = "Ошибка чтения: $error"
            } catch (e: Exception) {
                message = "Ошибка чтения: " + (e.message ?: "нет соединения")
                if (!Shizuku.pingBinder()) disconnected("Shizuku остановлен")
            } finally {
                busy = false
            }
        }
    }

    private fun consumeResult(raw: String) {
        val json = JSONObject(raw)
        val packageJson = json.optJSONObject("packages") ?: JSONObject()
        val packageStates = PACKAGE_OPTIONS.associate { option ->
            option.packageId to packageJson.optString(option.packageId, "missing")
        }
        val mainline = json.optJSONObject("mainline")
        state = KeeperState(
            packages = packageStates,
            ota = json.optString("ota", "unknown"),
            sessions = mainline?.optString("sessions") ?: "Не проверено",
            reason = mainline?.optString("reason") ?: "Не определена"
        )
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(binderReceived)
        Shizuku.removeBinderDeadListener(binderDead)
        Shizuku.removeRequestPermissionResultListener(permissionListener)
        if (binding || privileged != null) {
            try { Shizuku.unbindUserService(serviceArgs, serviceConnection, false) }
            catch (_: Exception) { }
        }
        super.onDestroy()
    }
}

@Composable
private fun KeeperContent(
    state: KeeperState,
    connection: String,
    connected: Boolean,
    busy: Boolean,
    message: String,
    hasSnapshot: Boolean,
    confirmation: String?,
    onConnect: () -> Unit,
    onRefresh: () -> Unit,
    onAction: (String) -> Unit,
    onAsk: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val canUse = connected && !busy
    Scaffold { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding)
                .verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("UpdateKeeper", style = MaterialTheme.typography.headlineMedium)
            Text("Управление системными обновлениями через Shizuku", style = MaterialTheme.typography.bodyMedium)
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(connection, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onConnect, enabled = !busy) { Text("Подключить") }
                        OutlinedButton(onClick = onRefresh, enabled = canUse) { Text("Обновить") }
                    }
                }
            }

            Text("Компоненты обновления", style = MaterialTheme.typography.titleLarge)
            val visiblePackages = PACKAGE_OPTIONS.filter { state.packages[it.packageId] != "missing" }
            if (visiblePackages.isEmpty()) {
                Text("Состояние пакетов ещё не получено или поддерживаемые компоненты не обнаружены.")
            }
            visiblePackages.forEach { option ->
                SettingToggle(
                    title = option.title,
                    description = option.packageId,
                    state = state.packages[option.packageId] ?: "unknown",
                    enabled = canUse,
                    onChecked = { enabled ->
                        onAction("set|${option.packageId}|${if (enabled) "enabled" else "disabled"}")
                    }
                )
            }

            SettingToggle(
                title = "Автоматическое OTA",
                description = "global ota_disable_automatic_update",
                state = when (state.ota) {
                    "0" -> "enabled"
                    "1" -> "disabled"
                    "null" -> "system"
                    else -> "unknown"
                },
                enabled = canUse,
                onChecked = { enabled -> onAction("ota|${if (enabled) "enabled" else "disabled"}") }
            )

            MainlineInfo(state)
            HorizontalDivider()
            Button(
                onClick = { onAsk("restrict") },
                enabled = canUse,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Отключить все найденные компоненты") }
            OutlinedButton(
                onClick = { onAsk("restore_saved") },
                enabled = canUse && hasSnapshot,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Восстановить состояние до отключения") }
            OutlinedButton(
                onClick = { onAsk("defaults") },
                enabled = canUse,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Сбросить к системным значениям") }

            if (message.isNotBlank()) {
                Text(message, color = if (message.startsWith("Ошибка") || message.startsWith("Не все")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
            Text(
                "Галочка означает, что соответствующая функция включена. Отключённый пакет или запрещённое автоматическое OTA отображаются без галочки. " +
                    "Наличие Mainline-сессий и его метаданных не позволяет гарантировать блокировку всех механизмов обновления. " +
                    "После перезагрузки Shizuku без root обычно нужно запускать заново.",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }

    if (confirmation != null) {
        val title = when (confirmation) {
            "restrict" -> "Отключить обновления?"
            "restore_saved" -> "Восстановить предыдущее состояние?"
            else -> "Сбросить к системным значениям?"
        }
        val body = when (confirmation) {
            "restrict" -> "Будут отключены все обнаруженные поддерживаемые компоненты Google и Samsung, а автоматическое OTA будет запрещено. Перед этим текущее состояние будет сохранено."
            "restore_saved" -> "Будут восстановлены состояния пакетов и OTA, сохранённые непосредственно перед последним массовым отключением."
            else -> "Для поддерживаемых пакетов будут сброшены пользовательские overrides, а настройка OTA будет удалена. Это системные значения по умолчанию, не снимок предыдущего состояния."
        }
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(title) },
            text = { Text(body) },
            confirmButton = { Button(onClick = onConfirm) { Text("Применить") } },
            dismissButton = { OutlinedButton(onClick = onDismiss) { Text("Отмена") } }
        )
    }
}

@Composable
private fun SettingToggle(
    title: String,
    description: String,
    state: String,
    enabled: Boolean,
    onChecked: (Boolean) -> Unit
) {
    val checked = state == "enabled" || state == "system"
    val label = when (state) {
        "enabled" -> "Включено"
        "disabled" -> "Отключено"
        "system" -> "Системное значение (переопределение отсутствует)"
        "unknown" -> "Состояние неизвестно"
        else -> state
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(description, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(6.dp))
                Text(label, style = MaterialTheme.typography.bodyMedium)
            }
            Switch(
                checked = checked,
                onCheckedChange = onChecked,
                enabled = enabled && state != "unknown"
            )
        }
    }
}

@Composable
private fun MainlineInfo(state: KeeperState) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var uptime by androidx.compose.runtime.remember { mutableStateOf(android.os.SystemClock.elapsedRealtime()) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            uptime = android.os.SystemClock.elapsedRealtime()
            kotlinx.coroutines.delay(60000)
        }
    }
    val boot = java.text.DateFormat.getDateTimeInstance()
        .format(java.util.Date(System.currentTimeMillis() - uptime))
    val version = try {
        context.packageManager.getPackageInfo("com.google.android.modulemetadata", 0).versionName.orEmpty()
    } catch (_: Exception) { "" }
    val date = Regex("""\b\d{4}-\d{2}-\d{2}\b""").find(version)?.value ?: "Не определена"
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Google Play System Update (Mainline)", style = MaterialTheme.typography.titleMedium)
            Text("Дата по метаданным: $date")
            Text("Версия метаданных: ${version.ifBlank { "Недоступна" }}")
            Text("Готовые системные сессии: ${state.sessions}")
            Text("Последняя загрузка (расчёт): $boot")
            Text("Время работы: ${uptime / 86400000} д. ${uptime / 3600000 % 24} ч. ${uptime / 60000 % 60} мин.")
            Text("Причина загрузки: ${state.reason}")
            Text(
                "Готовые сессии могут относиться не только к Mainline. Их отсутствие не гарантирует отсутствие будущих обновлений.",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}
