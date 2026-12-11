package com.omni.wifi.audit.domain.diagnostic.modules

import android.content.Context
import android.os.Build
import com.omni.wifi.audit.domain.diagnostic.*
import com.omni.wifi.audit.domain.diagnostic.providers.LinuxCommandDataProvider
import com.omni.wifi.audit.domain.diagnostic.providers.ProcFsDataProvider
import com.omni.wifi.audit.domain.model.AccessPointInfo

class HardwareInspectorModule : IDiagnosticModule {
    override val id: String = "hw_inspector"
    override val title: String = "Аппаратная платформа SoC и архитектура"
    override val description: String = "Инспекция чипсета, ядер процессора, платы и поддерживаемых ABI текущего устройства."
    override val category: ModuleCategory = ModuleCategory.HARDWARE
    override val version: String = "1.0.0"

    override suspend fun execute(
        context: Context,
        target: AccessPointInfo,
        allAccessPoints: List<AccessPointInfo>,
        onEvent: suspend (DiagnosticEvent) -> Unit
    ): DiagnosticReport {
        val logs = mutableListOf<String>()
        val dataItems = mutableListOf<DiagnosticDataItem>()
        val sources = mutableListOf(DataSourceOrigin.ANDROID_HAL, DataSourceOrigin.LINUX_PROCFS)

        onEvent(DiagnosticEvent.StatusChange(DiagnosticStatus.RUNNING, "Опрос аппаратной платформы..."))
        onEvent(DiagnosticEvent.Progress("Чтение данных CPU и платы", 1, 3))
        logs.add("[*] Запуск инспекции аппаратной платформы устройства...")

        val cpuInfo = ProcFsDataProvider.readCpuInfo()
        val board = Build.BOARD?.ifBlank { "Не определена" } ?: "Не определена"
        val hardware = Build.HARDWARE?.ifBlank { "Не определена" } ?: "Не определена"
        val model = Build.MODEL?.ifBlank { "Не определена" } ?: "Не определена"
        val device = Build.DEVICE?.ifBlank { "Не определено" } ?: "Не определено"
        val abis = Build.SUPPORTED_ABIS.joinToString(", ").ifBlank { "Не определены" }

        logs.add("    • Модель: $model ($device)")
        logs.add("    • Плата (Board): $board")
        logs.add("    • Платформа (Hardware): $hardware")
        logs.add("    • Поддерживаемые ABI: $abis")

        dataItems.add(DiagnosticDataItem("Модель устройства", "$model ($device)", DataSourceOrigin.ANDROID_HAL))
        dataItems.add(DiagnosticDataItem("Плата (Board)", board, DataSourceOrigin.ANDROID_HAL))
        dataItems.add(DiagnosticDataItem("Платформа SoC", hardware, DataSourceOrigin.ANDROID_HAL))
        dataItems.add(DiagnosticDataItem("Поддерживаемые ABI", abis, DataSourceOrigin.ANDROID_HAL))

        onEvent(DiagnosticEvent.Progress("Анализ /proc/cpuinfo", 2, 3))
        cpuInfo["Hardware"]?.let {
            logs.add("    • /proc/cpuinfo Hardware: $it")
            dataItems.add(DiagnosticDataItem("CPU Hardware", it, DataSourceOrigin.LINUX_PROCFS))
        }
        cpuInfo["Processor"]?.let {
            logs.add("    • Архитектура процессора: $it")
            dataItems.add(DiagnosticDataItem("Процессор", it, DataSourceOrigin.LINUX_PROCFS))
        }
        cpuInfo["model name"]?.let {
            logs.add("    • Модель процессора: $it")
            dataItems.add(DiagnosticDataItem("Модель процессора", it, DataSourceOrigin.LINUX_PROCFS))
        }
        cpuInfo["CPU architecture"]?.let {
            dataItems.add(DiagnosticDataItem("Архитектура CPU", it, DataSourceOrigin.LINUX_PROCFS))
        }

        val propRes = LinuxCommandDataProvider.runSh("getprop ro.board.platform")
        val platformProp = propRes.stdout.takeIf { propRes.exitCode == 0 && it.isNotBlank() }
        if (platformProp != null) {
            logs.add("    • ro.board.platform: $platformProp")
            dataItems.add(DiagnosticDataItem("Платформа", platformProp, DataSourceOrigin.ANDROID_HAL))
        } else {
            logs.add("[i] Свойство ro.board.platform недоступно: ${propRes.stderr.ifBlank { "нет доступа" }}")
        }

        val socProp = LinuxCommandDataProvider.runSh("getprop ro.soc.model")
        socProp.stdout.takeIf { socProp.exitCode == 0 && it.isNotBlank() }?.let {
            logs.add("    • ro.soc.model: $it")
            dataItems.add(DiagnosticDataItem("SoC", it, DataSourceOrigin.ANDROID_HAL))
        }

        onEvent(DiagnosticEvent.Progress("Оценка данных платформы", 3, 3))
        val platformText = listOf(platformProp.orEmpty(), hardware, board, socProp.stdout).joinToString(" ")
        val isQualcomm = platformText.contains("qcom", ignoreCase = true) ||
                platformText.contains("qualcomm", ignoreCase = true) ||
                platformText.contains("sdm", ignoreCase = true) ||
                platformText.contains("sm", ignoreCase = true)

        val cores = Runtime.getRuntime().availableProcessors()
        logs.add("    • Доступно ядер CPU: $cores")
        dataItems.add(DiagnosticDataItem("Ядра CPU", cores.toString(), DataSourceOrigin.LINUX_PROCFS))

        val hasRealData = platformProp != null || hardware != "Не определена" || board != "Не определена"
        val status = if (hasRealData) DiagnosticStatus.SUPPORTED else DiagnosticStatus.UNKNOWN
        val summary = buildString {
            append("Платформа: $hardware ($board)")
            if (platformProp != null) append(", ro.board.platform=$platformProp")
            append(". ABI: $abis, ядер CPU: $cores")
            if (isQualcomm) append(". Обнаружен SoC Qualcomm")
        }
        logs.add(if (hasRealData) "[+] Аппаратные параметры прочитаны" else "[-] Аппаратные параметры недоступны")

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
