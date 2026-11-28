package top.datapasa.updatekeeper

import android.content.ComponentName
import android.content.Intent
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

private data class Values(
    val play: String = "unknown",
    val factory: String = "unknown",
    val ota: String = "unknown",
    val sessions: String = "Не проверено",
    val reason: String = "Не определена"
)

class MainActivity : ComponentActivity() {

    private var values by mutableStateOf(Values())
    private var connectionText by mutableStateOf("Проверяем Shizuku…")
    private var connected by mutableStateOf(false)
    private var busy by mutableStateOf(false)
    private var message by mutableStateOf("")
    private var confirmation by mutableStateOf<String?>(null)
    private var privileged: IControlService? = null
    private var binding = false

    private val serviceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(packageName, PrivilegedService::class.java.name))
            .daemon(false)
            .processNameSuffix("updatekeeper")
            .version(2)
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
                Content(
                    values = values,
                    connection = connectionText,
                    connected = connected,
                    busy = busy,
                    message = message,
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
        values = Values()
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

    private fun perform(action: String) = execute(action)

    private fun execute(action: String) {
        val service = privileged ?: run {
            checkConnection(true)
            return
        }
        if (busy) return
        busy = true
        message = ""
        lifecycleScope.launch {
            try {
                val raw = withContext(Dispatchers.IO) { service.execute(action) }
                val json = JSONObject(raw)
                if (json.has("play") && json.has("factory") && json.has("ota")) {
                    values = Values(
                        play = json.getString("play"),
                        factory = json.getString("factory"),
                        ota = json.getString("ota"),
                        sessions = json.optJSONObject("mainline")?.optString("sessions") ?: "Не проверено",
                        reason = json.optJSONObject("mainline")?.optString("reason") ?: "Не определена"
                    )
                }
                val error = json.optString("error", "")
                message = if (error.isNotEmpty()) {
                    "Не все операции выполнены: " + error
                } else if (action == "read") {
                    ""
                } else {
                    "Изменения применены и проверены"
                }
            } catch (e: Exception) {
                message = "Ошибка операции: " + (e.message ?: "нет соединения")
                if (!Shizuku.pingBinder()) disconnected("Shizuku остановлен")
            } finally {
                busy = false
            }
        }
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
private fun Content(
    values: Values,
    connection: String,
    connected: Boolean,
    busy: Boolean,
    message: String,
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
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("UpdateKeeper", style = MaterialTheme.typography.headlineMedium)
            Text("Управление обновлениями Android через Shizuku", style = MaterialTheme.typography.bodyMedium)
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
            SettingToggle(
                "Google Play Store",
                "com.android.vending",
                values.play,
                canUse,
                onAction,
                "play_on",
                "play_off"
            )
            SettingToggle(
                "Factory OTA",
                "com.google.android.factoryota",
                values.factory,
                canUse,
                onAction,
                "factory_on",
                "factory_off"
            )
            SettingToggle(
                "Автоматическое OTA",
                "Настройка разработчика: ota_disable_automatic_update",
                when (values.ota) {
                    "1" -> "disabled"
                    "0" -> "enabled"
                    "null" -> "system"
                    else -> "unknown"
                },
                canUse,
                onAction,
                "ota_on",
                "ota_off"
            )
            MainlineInfo(values)
            HorizontalDivider()
            Button(
                onClick = { onAsk("restrict") },
                enabled = canUse,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Ограничить все обновления") }
            OutlinedButton(
                onClick = { onAsk("restore") },
                enabled = canUse,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Восстановить системные значения") }
            if (message.isNotBlank()) {
                Text(message, color = MaterialTheme.colorScheme.error)
            }
            Text(
                "Отключение трёх настроек не гарантирует блокировку Google Play System Update (Mainline). " +
                    "После перезагрузки Shizuku без root обычно нужно запускать заново.",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
    if (confirmation != null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(if (confirmation == "restore") "Восстановить настройки?" else "Ограничить обновления?") },
            text = {
                Text(
                    if (confirmation == "restore") {
                        "Состояние пакетов будет сброшено к системному значению по умолчанию, " +
                            "а пользовательская настройка OTA удалена. Это не сброс телефона."
                    } else {
                        "Google Play Store и Factory OTA будут отключены, автоматическое OTA — запрещено. " +
                            "Mainline может продолжить обновляться."
                    }
                )
            },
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
    onAction: (String) -> Unit,
    enableAction: String,
    disableAction: String
) {
    val missing = state == "missing"
    val checked = state == "enabled" || state == "system"
    val label = when (state) {
        "enabled" -> "Включено"
        "disabled" -> "Отключено"
        "missing" -> "Пакет отсутствует"
        "system" -> "Системное значение (не переопределено)"
        else -> "Состояние неизвестно"
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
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
                onCheckedChange = { turnOn ->
                    onAction(if (turnOn) enableAction else disableAction)
                },
                enabled = enabled && !missing && state != "unknown"
            )
        }
    }
}

@Composable
private fun MainlineInfo(values: Values) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var uptime by androidx.compose.runtime.remember { mutableStateOf(android.os.SystemClock.elapsedRealtime()) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            uptime = android.os.SystemClock.elapsedRealtime()
            kotlinx.coroutines.delay(60000)
        }
    }
    val boot = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(System.currentTimeMillis() - uptime))
    val version = try {
        context.packageManager.getPackageInfo("com.google.android.modulemetadata", 0).versionName.orEmpty()
    } catch (_: Exception) { "" }
    val date = Regex("""\b\d{4}-\d{2}-\d{2}\b""").find(version)?.value ?: "Не определена"
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Google Play System Update (Mainline)", style = MaterialTheme.typography.titleMedium)
            Text("Дата по метаданным: $date")
            Text("Версия метаданных: ${version.ifBlank { "Недоступна" }}")
            Text("Готовые системные сессии: ${values.sessions}")
            Text("Последняя загрузка (расчёт): $boot")
            Text("Время работы: ${uptime / 86400000} д. ${uptime / 3600000 % 24} ч. ${uptime / 60000 % 60} мин.")
            Text("Причина загрузки: ${values.reason}")
            Text("Готовые сессии могут относиться не только к Mainline. Их отсутствие не гарантирует отсутствие будущих обновлений.", style = MaterialTheme.typography.bodySmall)
        }
    }
}
