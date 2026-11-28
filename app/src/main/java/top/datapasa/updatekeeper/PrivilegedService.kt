package top.datapasa.updatekeeper

import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Shizuku UserService; runs as Android's shell user (or root when using Sui).
 * Only fixed, pre-approved command sequences are accepted over Binder.
 */
class PrivilegedService : IControlService.Stub() {

    override fun execute(action: String): String {
        return when (action) {
            "read" -> readState().toString()
            "play_on" -> applyThenRead(arrayOf("pm", "enable", "--user", "0", PLAY))
            "play_off" -> applyThenRead(arrayOf("pm", "disable-user", "--user", "0", PLAY))
            "factory_on" -> applyThenRead(arrayOf("pm", "enable", "--user", "0", FACTORY))
            "factory_off" -> applyThenRead(arrayOf("pm", "disable-user", "--user", "0", FACTORY))
            "ota_on" -> applyThenRead(arrayOf("settings", "put", "global", OTA_KEY, "0"))
            "ota_off" -> applyThenRead(arrayOf("settings", "put", "global", OTA_KEY, "1"))
            "restore" -> applyMultiple(
                listOf(
                    arrayOf("pm", "default-state", "--user", "0", PLAY),
                    arrayOf("pm", "default-state", "--user", "0", FACTORY),
                    arrayOf("settings", "delete", "global", OTA_KEY)
                )
            )
            "restrict" -> applyMultiple(
                listOf(
                    arrayOf("pm", "disable-user", "--user", "0", PLAY),
                    arrayOf("pm", "disable-user", "--user", "0", FACTORY),
                    arrayOf("settings", "put", "global", OTA_KEY, "1")
                )
            )
            else -> JSONObject().put("error", "Unknown operation").toString()
        }
    }

    private fun applyThenRead(command: Array<String>): String = applyMultiple(listOf(command))

    private fun applyMultiple(commands: List<Array<String>>): String {
        val errors = mutableListOf<String>()
        commands.forEach { command ->
            try {
                run(command)
            } catch (e: Exception) {
                errors += command[0] + ": " + (e.message ?: "unknown error")
            }
        }
        val result = try {
            readState()
        } catch (e: Exception) {
            JSONObject().put("error", "Reading state failed: " + (e.message ?: "unknown"))
        }
        if (errors.isNotEmpty()) result.put("error", errors.joinToString("; "))
        return result.toString()
    }

    private fun readState(): JSONObject {
        return JSONObject()
            .put("play", packageState(PLAY))
            .put("factory", packageState(FACTORY))
            .put("ota", run(arrayOf("settings", "get", "global", OTA_KEY)).trim())
            .put("mainline", mainlineInfo())
    }

    private fun mainlineInfo(): JSONObject {
        fun read(vararg command: String): String =
            try { run(arrayOf(*command)).trim() } catch (_: Exception) { "" }
        val sessions = try {
            val output = run(arrayOf("pm", "list", "staged-sessions", "--only-ready")).trim()
            when {
                output.isEmpty() -> "Не обнаружены"
                output.lineSequence().any { it.contains("sessionId", ignoreCase = true) } -> "Внимание: есть подготовленные системные сессии"
                else -> "Не удалось определить"
            }
        } catch (_: Exception) { "Недоступно" }
        return JSONObject().put("sessions", sessions)
            .put("reason", read("getprop", "sys.boot.reason").ifBlank {
                read("getprop", "ro.boot.bootreason")
            }.ifBlank { "Недоступно" })
    }

    private fun packageState(packageId: String): String {
        val installed = run(arrayOf("pm", "list", "packages", "--user", "0", packageId))
        if (!hasPackage(installed, packageId)) return "missing"
        val disabled = run(arrayOf("pm", "list", "packages", "-d", "--user", "0", packageId))
        return if (hasPackage(disabled, packageId)) "disabled" else "enabled"
    }

    private fun hasPackage(output: String, packageId: String): Boolean =
        output.lineSequence().any { it.trim() == "package:" + packageId }

    private fun run(command: Array<String>): String {
        val process = ProcessBuilder(*command)
            .redirectErrorStream(true)
            .start()
        try {
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                throw IllegalStateException("Command timed out")
            }
            val output = process.inputStream.bufferedReader().use { it.readText().take(4096) }
            if (process.exitValue() != 0) {
                throw IllegalStateException(output.trim().take(300))
            }
            return output
        } finally {
            process.destroy()
        }
    }

    /** Shizuku may call this reflectively when destroying its UserService. */
    fun destroy() {
        System.exit(0)
    }

    companion object {
        private const val PLAY = "com.android.vending"
        private const val FACTORY = "com.google.android.factoryota"
        private const val OTA_KEY = "ota_disable_automatic_update"
    }
}
