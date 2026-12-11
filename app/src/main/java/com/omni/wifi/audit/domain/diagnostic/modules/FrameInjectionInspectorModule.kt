package com.omni.wifi.audit.domain.diagnostic.modules

import android.content.Context
import com.omni.wifi.audit.domain.diagnostic.*
import com.omni.wifi.audit.domain.hardware.WifiDriverInspector
import com.omni.wifi.audit.domain.model.AccessPointInfo

class FrameInjectionInspectorModule : IDiagnosticModule {
    override val id: String = "frame_injection_inspector"
    override val title: String = "Инъекция беспроводных кадров (Packet Injection)"
    override val description: String = "Проверка готовности драйвера к передаче произвольных 802.11 кадров на основе реальных возможностей адаптера."
    override val category: ModuleCategory = ModuleCategory.WIRELESS_CAPABILITY
    override val version: String = "1.0.0"
    override val requiresRoot: Boolean = true
    override val dependencies: List<String> = listOf("monitor_mode_inspector")

    override suspend fun execute(
        context: Context,
        target: AccessPointInfo,
        allAccessPoints: List<AccessPointInfo>,
        onEvent: suspend (DiagnosticEvent) -> Unit
    ): DiagnosticReport {
        val logs = mutableListOf<String>()
        val dataItems = mutableListOf<DiagnosticDataItem>()
        val sources = mutableListOf(DataSourceOrigin.ROOT_SHELL, DataSourceOrigin.IW_CLI)

        onEvent(DiagnosticEvent.StatusChange(DiagnosticStatus.RUNNING, "Проверка поддержки инъекции пакетов..."))
        onEvent(DiagnosticEvent.Progress("Проверка статуса режима монитора", 1, 3))
        logs.add("[*] Запуск диагностики возможности инъекции 802.11 кадров...")

        val monitorReport = DiagnosticResultRepository.getLatestReport(target.bssid, "monitor_mode_inspector")
        val monitorSupported = monitorReport?.status == DiagnosticStatus.SUPPORTED
        if (monitorReport == null) {
            logs.add("[i] Отчет Monitor Mode для этой сети ещё не создан")
        } else if (!monitorSupported) {
            logs.add("[-] Базовое требование не выполнено: Monitor Mode не подтверждён")
        } else {
            logs.add("[+] Monitor Mode подтверждён предыдущей проверкой")
        }

        onEvent(DiagnosticEvent.Progress("Опрос возможностей драйвера", 2, 3))
        val inspection = WifiDriverInspector.inspect()
        val driver = inspection.driver
        logs.add("    • Драйвер: ${driver.driverName}")
        logs.add("    • Чипсет: ${driver.chipset}")
        logs.add("    • Интерфейс: ${driver.interfaceName} (${if (driver.isInterfaceUp) "up" else "down"})")
        dataItems.add(DiagnosticDataItem("Драйвер", driver.driverName, DataSourceOrigin.KERNEL_MODULE))
        dataItems.add(DiagnosticDataItem("Аппаратный чипсет", driver.chipset, DataSourceOrigin.KERNEL_MODULE))
        dataItems.add(DiagnosticDataItem("Интерфейс", driver.interfaceName, DataSourceOrigin.LINUX_SYSFS))

        onEvent(DiagnosticEvent.Progress("Оценка поддержки инъекции", 3, 3))
        val injectionSupported = driver.isPacketInjectionSupported && monitorSupported
        val status = when {
            injectionSupported -> DiagnosticStatus.SUPPORTED
            monitorSupported -> DiagnosticStatus.UNSUPPORTED
            driver.interfaceName == "Не обнаружен" -> DiagnosticStatus.UNKNOWN
            else -> DiagnosticStatus.UNSUPPORTED
        }

        driver.notes.forEach { logs.add("[i] $it") }

        dataItems.add(DiagnosticDataItem(
            "Frame Injection (Raw 802.11)",
            if (injectionSupported) "Поддерживается" else "Не подтверждено драйвером",
            DataSourceOrigin.ROOT_SHELL,
            status
        ))

        val summary = when (status) {
            DiagnosticStatus.SUPPORTED -> {
                logs.add("[+] Драйвер сообщает о поддержке передачи произвольных кадров")
                "Инъекция кадров поддерживается драйвером ${driver.driverName}."
            }
            DiagnosticStatus.UNSUPPORTED -> {
                logs.add("[-] Packet Injection не подтверждена для драйвера ${driver.driverName}")
                logs.add("[i] Активные тесты передачи кадров не запускаются; проверка только по возможностям драйвера")
                "Инъекция кадров не подтверждена возможностями драйвера."
            }
            else -> {
                logs.add("[i] Беспроводной интерфейс не найден, оценка невозможна")
                "Не удалось определить поддержку инъекции кадров."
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
}
