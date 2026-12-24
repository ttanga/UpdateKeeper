package top.datapasa.updatekeeper

import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Shizuku UserService. Binder accepts only fixed actions and a strict package allowlist.
 */
class PrivilegedService : IControlService.Stub() {

    override fun execute(action: String): String {
        return try {
            when {
                action == "read" -> readState().toString()
                action == "restrict" -> applyMultiple(
                    installedPackageIds().map { arrayOf("pm", "disable-user", "--user", "0", it) } +
                        listOf(arrayOf("settings", "put", "global", OTA_KEY, "1"))
                )
                action == "defaults" -> applyMultiple(
                    installedPackageIds().map { arrayOf("pm", "default-state", "--user", "0", it) } +
                        listOf(arrayOf("settings", "delete", "global", OTA_KEY))
                )
                action.startsWith("set|") -> setOne(action)
                action.startsWith("ota|") -> setOta(action)
                action.startsWith("restore|") -> restoreSnapshot(action.removePrefix("restore|"))
                else -> JSONObject().put("error", "Unknown operation").toString()
            }
        } catch (e: Exception) {
            JSONObject().put("error", e.message ?: "Unknown error").toString()
        }
    }

    private fun setOne(action: String): String {
        val parts = action.split("|")
        require(parts.size == 3) { "Invalid package operation" }
        val packageId = parts[1]
        val enabled = parts[2] == "enabled"
        require(parts[2] == "enabled" || parts[2] == "disabled") { "Invalid package state" }
        require(packageId in packageIds()) { "Package is not allowed" }
        val state = packageState(packageId)
        require(state != "missing") { "Package is not installed" }
        val command = if (enabled)
            arrayOf("pm", "enable", "--user", "0", packageId)
        else
            arrayOf("pm", "disable-user", "--user", "0", packageId)
        return applyMultiple(listOf(command))
    }

    private fun setOta(action: String): String {
        val parts = action.split("|")
        require(parts.size == 2 && (parts[1] == "enabled" || parts[1] == "disabled")) {
            "Invalid OTA operation"
        }
        val value = if (parts[1] == "enabled") "0" else "1"
        return applyMultiple(listOf(arrayOf("settings", "put", "global", OTA_KEY, value)))
    }

    private fun restoreSnapshot(raw: String): String {
        val snapshot = JSONObject(raw)
        val commands = mutableListOf<Array<String>>()
        val packages = snapshot.optJSONObject("packages") ?: JSONObject()
        packageIds().forEach { packageId ->
            val previous = packages.optString(packageId, "missing")
            if (previous == "enabled" || previous == "disabled") {
                if (packageState(packageId) != "missing") {
                    commands += if (previous == "enabled")
                        arrayOf("pm", "enable", "--user", "0", packageId)
                    else
                        arrayOf("pm", "disable-user", "--user", "0", packageId)
                }
            }
        }
        val ota = snapshot.optString("ota", "null")
        commands += if (ota == "null" || ota == "system")
            arrayOf("settings", "delete", "global", OTA_KEY)
        else if (ota == "0" || ota == "1")
            arrayOf("settings", "put", "global", OTA_KEY, ota)
        else throw IllegalArgumentException("Invalid saved OTA state")
        return applyMultiple(commands)
    }

    private fun readState(): JSONObject {
        val packages = JSONObject()
        packageIds().forEach { packages.put(it, packageState(it)) }
        val ota = run(arrayOf("settings", "get", "global", OTA_KEY)).trim()
        return JSONObject()
            .put("packages", packages)
            .put("ota", ota)
            .put("mainline", mainlineInfo())
    }

    private fun applyMultiple(commands: List<Array<String>>): String {
        val errors = mutableListOf<String>()
        commands.forEach { command ->
            try {
                run(command)
            } catch (e: Exception) {
                errors += command.joinToString(" ") + ": " + (e.message ?: "unknown error")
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

    private fun installedPackageIds(): List<String> = packageIds().filter { packageState(it) != "missing" }\n\n    private fun packageState(packageId: String): String {
        val installed = run(arrayOf("pm", "list", "packages", "--user", "0", packageId))
        if (!hasPackage(installed, packageId)) return "missing"
        val disabled = run(arrayOf("pm", "list", "packages", "-d", "--user", "0", packageId))
        return if (hasPackage(disabled, packageId)) "disabled" else "enabled"
    }

    private fun hasPackage(output: String, packageId: String): Boolean =
        output.lineSequence().any { it.trim() == "package:$packageId" }

    private fun mainlineInfo(): JSONObject {
        fun read(vararg command: String): String =
            try { run(arrayOf(*command)).trim() } catch (_: Exception) { "" }

        val sessions = try {
            val output = run(arrayOf("pm", "list", "staged-sessions", "--only-ready")).trim()
            when {
                output.isEmpty() -> "Не обнаружены"
                output.lineSequence().any { it.contains("sessionId", ignoreCase = true) } ->
                    "Внимание: есть подготовленные системные сессии"
                else -> "Не удалось определить"
            }
        } catch (_: Exception) { "Недоступно" }

        return JSONObject()
            .put("sessions", sessions)
            .put("reason", read("getprop", "sys.boot.reason").ifBlank {
                read("getprop", "ro.boot.bootreason")
            }.ifBlank { "Недоступно" })
    }

    private fun run(command: Array<String>): String {
        val process = ProcessBuilder(*command).redirectErrorStream(true).start()
        try {
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                throw IllegalStateException("Command timed out")
            }
            val output = process.inputStream.bufferedReader().use { it.readText().take(4096) }
            if (process.exitValue() != 0) {
                throw IllegalStateException(output.trim().take(300).ifBlank { "Exit ${process.exitValue()}" })
            }
            return output
        } finally {
            process.destroy()
        }
    }

    /** Called by Shizuku when the UserService is destroyed. */
    fun destroy() {
        System.exit(0)
    }

    companion object {
        private const val OTA_KEY = "ota_disable_automatic_update"
        private val PACKAGE_IDS = listOf(
            "com.android.vending",
            "com.google.android.factoryota",
            "com.wssyncmldm",
            "com.sec.android.soagent"
        )

        private fun packageIds(): List<String> = PACKAGE_IDS
    }
}
