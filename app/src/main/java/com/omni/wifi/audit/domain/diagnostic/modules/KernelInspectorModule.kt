package com.omni.wifi.audit.domain.diagnostic.modules

import android.content.Context
import android.os.Build
import com.omni.wifi.audit.domain.diagnostic.*
import com.omni.wifi.audit.domain.diagnostic.providers.LinuxCommandDataProvider
import com.omni.wifi.audit.domain.diagnostic.providers.ProcFsDataProvider
import com.omni.wifi.audit.domain.model.AccessPointInfo
import java.io.File

class KernelInspectorModule : IDiagnosticModule {
    override val id: String = "kernel_inspector"
    override val title: String = "Инспекция ядра Linux и ОС"
    override val description: String = "Анализ версии ядра Linux, сборки ОС Android и текущего режима SELinux."
    override val category: ModuleCategory = ModuleCategory.KERNEL_DRIVER
    override val version: String = "1.0.0"

    override suspend fun execute(
        context: Context,
        target: AccessPointInfo,
        allAccessPoints: List<AccessPointInfo>,
        onEvent: suspend (DiagnosticEvent) -> Unit
    ): DiagnosticReport {
        val logs = mutableListOf<String>()
        val dataItems = mutableListOf<DiagnosticDataItem>()
        val sources = mutableListOf(DataSourceOrigin.LINUX_PROCFS, DataSourceOrigin.ANDROID_HAL)

        onEvent(DiagnosticEvent.StatusChange(DiagnosticStatus.RUNNING, "Опрос ядра Linux и ОС..."))
        onEvent(DiagnosticEvent.Progress("Чтение версии ядра", 1, 3))
        logs.add("[*] Запуск инспекции ядра Linux и системного окружения...")

        val kernelVer = ProcFsDataProvider.readKernelVersion()
        val kernelReadable = kernelVer.isNotBlank() && !kernelVer.startsWith("Ошибка") && kernelVer != "Недоступно"
        logs.add(if (kernelReadable) "    • Версия ядра: $kernelVer" else "    • Версия ядра недоступна: $kernelVer")
        dataItems.add(DiagnosticDataItem("Ядро Linux", kernelVer.take(120), DataSourceOrigin.LINUX_PROCFS))

        onEvent(DiagnosticEvent.Progress("Анализ версии Android и ROM", 2, 3))
        val androidVer = Build.VERSION.RELEASE?.ifBlank { "Не определена" } ?: "Не определена"
        val sdkInt = Build.VERSION.SDK_INT
        val fingerprint = Build.FINGERPRINT ?: "Не определен"
        val romDisplay = Build.DISPLAY?.ifBlank { "Не определена" } ?: "Не определена"

        logs.add("    • Android: $androidVer (API $sdkInt)")
        logs.add("    • Display/ROM: $romDisplay")
        logs.add("    • Fingerprint: $fingerprint")
        dataItems.add(DiagnosticDataItem("Версия Android", "$androidVer (API $sdkInt)", DataSourceOrigin.ANDROID_HAL))
        dataItems.add(DiagnosticDataItem("Прошивка (ROM)", romDisplay, DataSourceOrigin.ANDROID_HAL))
        dataItems.add(DiagnosticDataItem("Build fingerprint", fingerprint.take(80), DataSourceOrigin.ANDROID_HAL))

        onEvent(DiagnosticEvent.Progress("Проверка SELinux", 3, 3))
        val selinuxMode = readSelinuxMode()
        logs.add("    • Режим SELinux: $selinuxMode")
        dataItems.add(DiagnosticDataItem("Режим SELinux", selinuxMode, DataSourceOrigin.LINUX_SYSFS))

        val kernelShort = Regex("\\d+\\.\\d+(?:\\.\\d+)?").find(kernelVer)?.value
        if (kernelShort != null) {
            logs.add("[+] Определена ветка ядра Linux $kernelShort")
        }

        val status = when {
            kernelReadable && selinuxMode != "Недоступно" -> DiagnosticStatus.SUPPORTED
            kernelReadable || selinuxMode != "Недоступно" -> DiagnosticStatus.PARTIAL
            else -> DiagnosticStatus.UNKNOWN
        }
        if (status == DiagnosticStatus.UNKNOWN) {
            logs.add("[-] Данные ядра и SELinux недоступны на этом устройстве")
        }

        val summary = "Ядро: ${kernelShort ?: kernelVer.take(24)}. ОС: Android $androidVer (API $sdkInt). SELinux: $selinuxMode."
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

    /** Reads SELinux state from sysfs first, then from getenforce. Never guesses. */
    private suspend fun readSelinuxMode(): String {
        try {
            val enforceFile = File("/sys/fs/selinux/enforce")
            if (enforceFile.canRead()) {
                when (enforceFile.readText().trim()) {
                    "1" -> return "Enforcing"
                    "0" -> return "Permissive"
                }
            }
        } catch (_: Exception) {
        }
        val result = LinuxCommandDataProvider.runSh("getenforce")
        return result.stdout.takeIf { result.exitCode == 0 && it.isNotBlank() } ?: "Недоступно"
    }
}
