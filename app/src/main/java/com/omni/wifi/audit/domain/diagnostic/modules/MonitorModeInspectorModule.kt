package com.omni.wifi.audit.domain.diagnostic.modules

import android.content.Context
import com.omni.wifi.audit.domain.diagnostic.*
import com.omni.wifi.audit.domain.diagnostic.providers.LinuxCommandDataProvider
import com.omni.wifi.audit.domain.diagnostic.providers.SysFsDataProvider
import com.omni.wifi.audit.domain.diagnostic.security.RootCapabilityManager
import com.omni.wifi.audit.domain.diagnostic.security.RootStatus
import com.omni.wifi.audit.domain.model.AccessPointInfo

class MonitorModeInspectorModule : IDiagnosticModule {
    override val id: String = "monitor_mode_inspector"
    override val title: String = "Режим монитора (Monitor Mode)"
    override val description: String = "Проверка поддержки перевода встроенного адаптера в режим пассивного перехвата кадров (Monitor Mode / 802.11 sniffer)."
    override val category: ModuleCategory = ModuleCategory.WIRELESS_CAPABILITY
    override val version: String = "1.0.0"
    override val requiresRoot: Boolean = true
    override val dependencies: List<String> = listOf("hw_inspector", "kernel_inspector", "driver_inspector")

    override suspend fun execute(
        context: Context,
        target: AccessPointInfo,
        allAccessPoints: List<AccessPointInfo>,
        onEvent: suspend (DiagnosticEvent) -> Unit
    ): DiagnosticReport {
        val logs = mutableListOf<String>()
        val dataItems = mutableListOf<DiagnosticDataItem>()
        val sources = mutableListOf(DataSourceOrigin.IW_CLI, DataSourceOrigin.ROOT_SHELL)

        onEvent(DiagnosticEvent.StatusChange(DiagnosticStatus.RUNNING, "Проверка поддержки режима монитора..."))
        onEvent(DiagnosticEvent.Progress("Проверка прав Root и интерфейса", 1, 3))
        logs.add("[*] Запуск диагностики режима монитора для беспроводного адаптера...")

        val rootCheck = RootCapabilityManager.inspectRoot()
        logs.add("    • Root статус: ${rootCheck.status}")
        dataItems.add(DiagnosticDataItem("Root доступ", rootCheck.status.name, DataSourceOrigin.ROOT_SHELL))
        if (rootCheck.status != RootStatus.ROOT_GRANTED) {
            logs.add("[-] Без Root-прав опрос nl80211 недоступен: ${rootCheck.details}")
        }

        val interfaces = SysFsDataProvider.listNetworkInterfaces()
        val wireless = interfaces.firstOrNull { it.isWireless }
        val ifaceName = wireless?.name
        if (wireless != null) {
            logs.add("    • Интерфейс: ${wireless.name} (${wireless.operstate})")
            dataItems.add(DiagnosticDataItem("Беспроводной интерфейс", "${wireless.name} [${wireless.operstate}]", DataSourceOrigin.LINUX_SYSFS))
        } else {
            logs.add("[!] Беспроводной интерфейс в /sys/class/net не найден")
        }

        onEvent(DiagnosticEvent.Progress("Опрос интерфейсов nl80211 через iw", 2, 3))
        val iwList = LinuxCommandDataProvider.runSu("iw list")
        val iwDev = LinuxCommandDataProvider.runSu("iw dev")
        val iwAvailable = iwList.exitCode == 0 && iwList.stdout.isNotBlank()
        logs.add(if (iwAvailable) "    • Вывод iw list получен" else "    • iw list недоступна: ${iwList.stderr.ifBlank { "нет утилиты или доступа" }}")

        val modes = parseSupportedModes(iwList.stdout)
        if (modes.isNotEmpty()) {
            logs.add("    • Поддерживаемые режимы интерфейса: ${modes.joinToString(", ")}")
            dataItems.add(DiagnosticDataItem("Режимы интерфейса", modes.joinToString(", "), DataSourceOrigin.IW_CLI))
        }
        if (iwDev.stdout.isNotBlank()) {
            logs.add("    • Активные интерфейсы: ${iwDev.stdout.lines().filter { it.contains("Interface ") }.joinToString("; ").ifBlank { "не перечислены" }}")
        }

        onEvent(DiagnosticEvent.Progress("Оценка поддержки monitor mode", 3, 3))
        val hasMonitor = iwAvailable && modes.any { it.contains("monitor", ignoreCase = true) }
        dataItems.add(DiagnosticDataItem(
            "nl80211 Monitor Mode",
            if (hasMonitor) "Поддерживается" else "Не поддерживается",
            DataSourceOrigin.IW_CLI,
            if (hasMonitor) DiagnosticStatus.SUPPORTED else DiagnosticStatus.UNSUPPORTED
        ))

        val status = when {
            hasMonitor -> DiagnosticStatus.SUPPORTED
            iwAvailable -> DiagnosticStatus.UNSUPPORTED
            else -> DiagnosticStatus.UNKNOWN
        }
        val summary = when (status) {
            DiagnosticStatus.SUPPORTED -> {
                logs.add("[+] Драйвер сообщает о поддержке Monitor Mode через nl80211")
                "Поддержка Monitor Mode подтверждена через nl80211 (${ifaceName ?: "wlan"})."
            }
            DiagnosticStatus.UNSUPPORTED -> {
                logs.add("[-] Режим монитора отсутствует в списке режимов драйвера")
                logs.add("[i] Для активации нужно ядро с патчем cfg80211 либо внешний адаптер")
                "Monitor Mode не поддержан драйвером. Режим интерфейса не изменялся."
            }
            else -> {
                logs.add("[i] Проверка невозможна: утилита iw недоступна или нет Root")
                "Не удалось определить поддержку Monitor Mode."
            }
        }

        onEvent(DiagnosticEvent.StatusChange(status, summary))

        return DiagnosticReport(
            moduleId = id,
            moduleTitle = title,
            category = category,
            targetBssid = target.bssid,
            targetSsid = target.ssid,
            status = status,
            summary = summary,
            logs = logs,
            dataItems = dataItems,
            sources = sources
        )
    }

    private fun parseSupportedModes(output: String): List<String> {
        val result = mutableListOf<String>()
        var inModes = false
        output.lineSequence().forEach { line ->
            if (line.contains("Supported interface modes", ignoreCase = true)) {
                inModes = true
                return@forEach
            }
            if (inModes) {
                val trimmed = line.trim()
                when {
                    trimmed.startsWith("*") -> result += trimmed.removePrefix("*").trim()
                    trimmed.isEmpty() -> Unit
                    !line.startsWith(" ") && !line.startsWith("\t") -> inModes = false
                }
            }
        }
        return result.distinct()
    }
}
