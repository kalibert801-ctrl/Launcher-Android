package com.aleksos.launcher

import android.content.Context
import android.system.Os
import com.winlator.core.EnvVars
import com.winlator.xconnector.UnixSocketConfig
import com.winlator.core.ProcessHelper
import java.io.File
import java.io.FileWriter

/**
 * Подготовка окружения Wine перед запуском программы:
 * диски C:/D:/Z:, переменные окружения, журнал ядра.
 */
object WineRuntime {

    const val WINEPREFIX = "/home/xuser/.wine"

    /** Журнал последнего запуска (вывод Wine/Box64/proot). */
    fun logFile(context: Context) = File(context.filesDir, "engine-log.txt")

    @Volatile private var logWriter: FileWriter? = null
    @Volatile private var logSize = 0L
    private const val LOG_LIMIT = 2L * 1024 * 1024

    /** Строка отладки Wine: «0138:trace:seh:…», «0024:err:…». */
    private val wineDebugLine = Regex("^[0-9a-f]{4}:(trace|warn|fixme|err):")
    private val hexNumber = Regex("[0-9A-Fa-f]{6,}")
    private val repeats = HashMap<String, Int>()
    private var skipped = 0

    init {
        // Вывод программ всегда читается (иначе Wine может «застрять» на полном буфере вывода)
        ProcessHelper.addDebugCallback { line -> writeLog(line) }
    }

    fun startLog(context: Context, header: String) {
        // конец прошлого журнала (как закрылся прошлый сеанс Windows) — оставляем в начале нового
        val previous = runCatching {
            java.io.RandomAccessFile(logFile(context), "r").use { f ->
                val n = minOf(f.length(), 1500L).toInt()
                f.seek(f.length() - n)
                ByteArray(n).also { f.readFully(it) }.toString(Charsets.UTF_8).lines().drop(1)
                    .filter { it.isNotBlank() }.takeLast(8)
            }
        }.getOrDefault(emptyList())
        synchronized(this) {
            runCatching { logWriter?.close() }
            logSize = 0
            repeats.clear()
            skipped = 0
            logWriter = runCatching { FileWriter(logFile(context), false) }.getOrNull()
        }
        if (previous.isNotEmpty()) {
            writeLog("--- конец прошлого сеанса ---")
            previous.forEach { writeLog("  $it") }
        }
        writeLog("=== AleksOS: $header ===")
    }

    fun writeLog(line: String) {
        synchronized(this) {
            val w = logWriter ?: return
            if (logSize > LOG_LIMIT) return
            // одинаковые строки отладки Wine (отличаются только адресами) — не больше 3 раз, остальное считаем:
            // иначе тысячи повторов вытесняют из журнала всё важное и тормозят программу
            if (wineDebugLine.containsMatchIn(line)) {
                val key = hexNumber.replace(line.substring(5), "#")
                if (repeats.size > 20_000) repeats.clear()
                val n = (repeats[key] ?: 0) + 1
                repeats[key] = n
                if (n > 3) {
                    if (++skipped % 2000 == 0) write(w, "… пропущено повторяющихся строк Wine: $skipped")
                    return
                }
            }
            write(w, line)
        }
    }

    private fun write(w: FileWriter, line: String) {
        runCatching {
            w.write(line); w.write("\n"); w.flush()
            logSize += line.length + 1
        }
    }

    fun readLogTail(context: Context, lines: Int = 80): String = runCatching {
        val all = logFile(context).readLines()
        all.takeLast(lines).joinToString("\n")
    }.getOrDefault("Журнал пуст")

    /**
     * Диски Windows: C: — системный (внутри ядра), D: — папка AleksOS, E: — вся память телефона,
     * Z: — Linux-корень ядра (нужен самому Wine). «Документы» и «Рабочий стол» Windows —
     * это папки AleksOS, чтобы файлы из Windows-программ сразу были видны на телефоне.
     */
    fun prepareDrives(context: Context) {
        val rootfs = EngineManager.rootfsDir(context)
        val dosdevices = File(rootfs, "home/xuser/.wine/dosdevices")
        dosdevices.mkdirs()
        dosdevices.listFiles()?.forEach { if (it.name.matches(Regex("[cdez]:"))) it.delete() }
        link("../drive_c", File(dosdevices, "c:"))
        link(FileOps.aleksosDir.absolutePath, File(dosdevices, "d:"))
        link(FileOps.storageRoot.absolutePath, File(dosdevices, "e:"))
        link("/", File(dosdevices, "z:"))

        if (FileOps.aleksosDir.isDirectory) {
            val profile = File(rootfs, "home/xuser/.wine/drive_c/users/xuser")
            linkFolder(File(profile, "Documents"), FileOps.documentsDir)
            linkFolder(File(profile, "Desktop"), FileOps.desktopDir)
        }

        installRussianLocale(context, rootfs)
        runCatching { writeDnsConfig(context, rootfs) }.onFailure { writeLog("Интернет (DNS): $it") }
        runCatching { applyDirectX(context, rootfs) }.onFailure { writeLog("DirectX: $it") }
        runCatching { applyBox64Version(context, rootfs) }.onFailure { writeLog("Box64: $it") }
        runCatching { applyGraphicsDriver(context, rootfs) }.onFailure { writeLog("Графика: $it") }
        runCatching { setAudioDriver(context, rootfs) }.onFailure { writeLog("Звук: $it") }
        runCatching { applyWindowsVersion(context, rootfs) }.onFailure { writeLog("Версия Windows: $it") }
        runCatching { applyNetworkAdaptersWorkaround(rootfs) }.onFailure { writeLog("Сеть: $it") }
        runCatching { WineStubPatches.apply(rootfs) }.onFailure { writeLog("Заплатки Wine: $it") }

        File(rootfs, "tmp").mkdirs()
        File(rootfs, "tmp").listFiles()?.forEach { FileOps.deleteRecursive(it) }
        File(rootfs, "home/xuser/.wine/drive_c/windows/temp").listFiles()?.forEach { FileOps.deleteRecursive(it) }

        // На случай пакета ядра без готового wine (пакет 1): берём 64-битный WoW64
        val bin = File(rootfs, "opt/wine/bin")
        copyIfMissing(File(bin, "wine-wow64"), File(bin, "wine"))
        copyIfMissing(File(bin, "wine-preloader-wow64"), File(bin, "wine-preloader"))
        for (f in listOf(File(bin, "wine"), File(bin, "wine-preloader"), File(bin, "wineserver"),
            File(rootfs, "usr/local/bin/box64"))) {
            if (f.isFile) runCatching { Os.chmod(f.path, 493) }   // 0755
        }
    }

    private fun link(target: String, linkFile: File) {
        runCatching { linkFile.delete(); Os.symlink(target, linkFile.path) }
    }

    private fun isLink(f: File) = runCatching { java.nio.file.Files.isSymbolicLink(f.toPath()) }.getOrDefault(false)

    /** Папку профиля Windows заменить ссылкой на папку AleksOS (только если она пустая). */
    private fun linkFolder(winDir: File, target: File) {
        target.mkdirs()
        if (isLink(winDir)) {
            if (runCatching { Os.readlink(winDir.path) }.getOrNull() == target.absolutePath) return
            winDir.delete()
        } else if (winDir.isDirectory) {
            if (!winDir.list().isNullOrEmpty()) return   // там уже что-то есть — не трогаем
            winDir.delete()
        }
        winDir.parentFile?.mkdirs()
        link(target.absolutePath, winDir)
    }

    /** Русская локаль Linux (собирается на GitHub и лежит в APK) — для русского языка Wine. */
    private const val RU_LOCALE = "ru_RU.utf8"

    private fun installRussianLocale(context: Context, rootfs: File) {
        val dst = File(rootfs, "usr/lib/locale/$RU_LOCALE")
        if (File(dst, "LC_CTYPE").isFile) return
        val assets = context.assets
        val files = runCatching { assets.list("locale/$RU_LOCALE") }.getOrNull() ?: return
        if (files.isEmpty()) return
        fun copy(assetPath: String, out: File) {
            val children = assets.list(assetPath).orEmpty()
            if (children.isNotEmpty()) {
                out.mkdirs()
                children.forEach { copy("$assetPath/$it", File(out, it)) }
            } else {
                out.parentFile?.mkdirs()
                assets.open(assetPath).use { input -> out.outputStream().use { input.copyTo(it) } }
            }
        }
        runCatching { copy("locale/$RU_LOCALE", dst) }
            .onFailure { writeLog("Не удалось установить русскую локаль: $it") }
    }

    /**
     * Звук: Wine выводит звук через ALSA, а ALSA-модуль из Winlator передаёт его в AleksOS
     * (ALSAServerComponent → AAudio Android). В реестре Wine: HKCU\Software\Wine\Drivers, Audio = alsa.
     */
    /**
     * Интернет внутри Wine: в образе ядра /etc/resolv.conf — ссылка на файл systemd, которого на телефоне нет,
     * поэтому программы не находили адреса сайтов. Пишем настоящий файл: DNS телефона + общедоступные запасные.
     */
    private fun writeDnsConfig(context: Context, rootfs: File) {
        val phone = runCatching {
            val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
            cm.getLinkProperties(cm.activeNetwork)?.dnsServers?.mapNotNull { it.hostAddress?.substringBefore('%') }
        }.getOrNull().orEmpty()
        val servers = (phone + listOf("8.8.8.8", "1.1.1.1")).distinct().take(3)   // glibc читает до 3 серверов
        val text = servers.joinToString("") { "nameserver $it\n" } + "options timeout:3 attempts:2\n"
        val conf = File(rootfs, "etc/resolv.conf")
        if (conf.isFile && !java.nio.file.Files.isSymbolicLink(conf.toPath()) && conf.readText() == text) return
        runCatching { java.nio.file.Files.deleteIfExists(conf.toPath()) }
        conf.writeText(text)
        val hosts = File(rootfs, "etc/hosts")
        if (hosts.isFile && !hosts.readText().contains("::1")) hosts.appendText("::1\tlocalhost\n")
        writeLog("Интернет: DNS ${servers.joinToString(", ")}")
    }

    /** PulseAudio выбран в BIOS («Звук»)? */
    fun usePulseAudio(context: Context) = SystemSettings(context).get(SystemSettings.AUDIO) == 0

    /** BIOS → Kernel → «Версия Windows»: какой Windows притворяется Wine (как в winecfg). */
    private fun applyWindowsVersion(context: Context, rootfs: File) {
        val i = SystemSettings(context).get(SystemSettings.WINDOWS_VERSION)
        val ver = SystemSettings.WINE_VERSIONS.getOrElse(i) { "win10" }
        setRegistryValues(File(rootfs, "home/xuser/.wine/user.reg"), "Software\\\\Wine", mapOf("\"Version\"" to "\"$ver\""))
        // как winecfg: ещё и сведения о системе в HKLM (их читают AIDA64, установщики и др.; в образе Winlator там Windows 7)
        // версия ядра, сборка, Service Pack, название, номер «10» для Windows 10/11
        data class Info(val nt: String, val build: String, val csd: String, val csdNum: Int, val name: String, val major: Int, val minor: Int)
        val info = when (ver) {
            "winxp64" -> Info("5.2", "3790", "Service Pack 2", 0x200, "Microsoft Windows XP", 0, 0)
            "win7" -> Info("6.1", "7601", "Service Pack 1", 0x100, "Windows 7 Professional", 0, 0)
            "win81" -> Info("6.3", "9600", "", 0, "Windows 8.1 Pro", 0, 0)
            "win11" -> Info("6.3", "22631", "", 0, "Windows 11 Pro", 10, 0)
            else -> Info("6.3", "19045", "", 0, "Windows 10 Pro", 10, 0)
        }
        val system = File(rootfs, "home/xuser/.wine/system.reg")
        val values = linkedMapOf<String, String?>(
            "\"CurrentVersion\"" to "\"${info.nt}\"",
            "\"CurrentBuild\"" to "\"${info.build}\"",
            "\"CurrentBuildNumber\"" to "\"${info.build}\"",
            "\"CSDVersion\"" to "\"${info.csd}\"",
            "\"ProductName\"" to "\"${info.name}\"",
        )
        // у Windows до 10 этих значений нет — удаляем, чтобы программы не видели «10»
        values["\"CurrentMajorVersionNumber\""] = if (info.major > 0) "dword:%08x".format(info.major) else null
        values["\"CurrentMinorVersionNumber\""] = if (info.major > 0) "dword:%08x".format(info.minor) else null
        setRegistryValues(system, "Software\\\\Microsoft\\\\Windows NT\\\\CurrentVersion", values)
        setRegistryValues(system, "System\\\\CurrentControlSet\\\\Control\\\\Windows", mapOf("\"CSDVersion\"" to "dword:%08x".format(info.csdNum)))
        writeLog("Версия Windows: ${SystemSettings(context).valueOf(SystemSettings.WINDOWS_VERSION)} (${info.nt}.${info.build})")
    }

    /**
     * Android 15+: if_nameindex() всегда возвращает ошибку (SELinux запрещает приложениям netlink RTM_GETLINK),
     * а nsiproxy.sys в Wine 9.2 это не проверяет: падает, не отпустив блокировку, и все запросы сетевых
     * адаптеров (GetAdaptersInfo, UuidCreateSequential, ipconfig, .NET NetworkInterface…) висят вечно —
     * например, Python 3.12+ зависает на «import uuid» (Layerforge на «Загружаю 3D-движок»).
     * В Wine это исправлено в MR 10628; у нас выключаем службу nsiproxy — такие запросы сразу получают
     * ошибку «адаптеров нет». Интернет (сокеты, DNS) от неё не зависит.
     */
    private fun applyNetworkAdaptersWorkaround(rootfs: File) {
        val broken = android.os.Build.VERSION.SDK_INT >= 35
        setRegistryValues(File(rootfs, "home/xuser/.wine/system.reg"), "System\\\\CurrentControlSet\\\\Services\\\\nsiproxy",
            mapOf("\"Start\"" to if (broken) "dword:00000004" else "dword:00000002"))
        if (broken) writeLog("Сеть: служба nsiproxy выключена (Android 15+: список сетевых адаптеров в Wine 9.2 зависал)")
    }

    private fun setAudioDriver(context: Context, rootfs: File) {
        val driver = if (usePulseAudio(context)) "pulse" else "alsa"
        setRegistryValues(File(rootfs, "home/xuser/.wine/user.reg"), "Software\\\\Wine\\\\Drivers", mapOf("\"Audio\"" to "\"$driver\""))
        writeLog("Звук: ${if (driver == "pulse") "PulseAudio" else "ALSA"}")
    }

    /**
     * Записать значения в раздел реестра пользователя Wine (user.reg). key — как в файле, с двойной «\»;
     * values: имя в кавычках → значение в формате реестра. Только когда Wine не запущен.
     */
    fun setRegistryValues(context: Context, key: String, values: Map<String, String>) =
        setRegistryValues(File(EngineManager.rootfsDir(context), "home/xuser/.wine/user.reg"), key, values)

    /** values: имя → значение в формате реестра; null — удалить значение. */
    private fun setRegistryValues(reg: File, key: String, values: Map<String, String?>) {
        if (!reg.isFile || values.isEmpty()) return
        val text = reg.readText()
        val header = "[$key]"
        val lines = values.mapNotNull { (k, v) -> v?.let { "$k=$it" } }
        val removed = values.filterValues { it == null }.keys
        val start = text.indexOf(header, ignoreCase = true)   // имена разделов реестра — без учёта регистра
        val updated = if (start < 0) {
            text.trimEnd() + "\n\n$header\n" + lines.joinToString("\n") + "\n"
        } else {
            val lineEnd = text.indexOf('\n', start).let { if (it < 0) text.length else it }
            val next = text.indexOf("\n[", lineEnd).let { if (it < 0) text.length else it }
            val section = text.substring(lineEnd, next)
            if (lines.all { section.contains(it) } && removed.none { k -> section.lines().any { it.startsWith("$k=", ignoreCase = true) } }) return
            val kept = section.lines().filterNot { line -> values.keys.any { line.startsWith("$it=", ignoreCase = true) } }
            text.substring(0, lineEnd) + "\n" + lines.joinToString("\n") + kept.joinToString("\n") + text.substring(next)
        }
        reg.writeText(updated)
    }

    // ---------- Версия Box64 (BIOS → Kernel → «Версия Box64») ----------

    const val BOX64_NEW = "0.4.4"

    fun box64NewInstalled(context: Context) =
        File(EngineManager.rootfsDir(context), "usr/local/bin/box64-$BOX64_NEW").isFile

    /** Какая версия Box64 будет работать: новая, если выбрана в BIOS и установлена. */
    fun box64Version(context: Context): String? =
        if (SystemSettings(context).get(SystemSettings.BOX64_VERSION) == 1 && box64NewInstalled(context)) BOX64_NEW else null

    /** Подменяем usr/local/bin/box64 нужной версией; исходная 0.2.9 сохраняется как box64-0.2.9. */
    private fun applyBox64Version(context: Context, rootfs: File) {
        val bin = File(rootfs, "usr/local/bin")
        val current = File(bin, "box64")
        val old = File(bin, "box64-0.2.9")
        if (!old.isFile && current.isFile) current.copyTo(old)
        val want = if (box64Version(context) != null) File(bin, "box64-$BOX64_NEW") else old
        if (!want.isFile) return
        if (current.isFile && current.length() == want.length()) return
        want.copyTo(current, overwrite = true)
        Os.chmod(current.path, 493)
        writeLog("Box64: ${if (want == old) "0.2.9" else BOX64_NEW}")
    }

    // ---------- Графический драйвер (BIOS → Графика → «Графический драйвер») ----------

    const val MESA_NEW = "25.0.7"
    /**
     * Сборка пакета (components/MESA, Release mesa-<сборка>). Первая сборка 25.0.7 не выводила кадр OpenGL
     * в окна (zink без доработки components/mesa_xlib_zink.py) — её считаем неустановленной.
     */
    const val MESA_PACKAGE = "25.0.7-2"
    private const val LIB64 = "usr/lib/aarch64-linux-gnu"
    private val MESA_FILES = listOf("libGL.so.1.7.0", "libvulkan_freedreno.so")

    fun mesaNewInstalled(context: Context): Boolean {
        val dir = File(EngineManager.rootfsDir(context), "$LIB64/aleksos-mesa-$MESA_NEW")
        return File(dir, "libvulkan_freedreno.so").isFile &&
            runCatching { File(dir, "REVISION").readText().trim() }.getOrNull() == MESA_PACKAGE
    }

    /** Какая графика работает — для журнала. */
    fun graphicsName(context: Context) =
        if (mesaVersion(context) != null) "Turnip + Zink $MESA_NEW" else "Turnip 24.1 + Zink 22"

    /** Какая Mesa будет работать: новая, если выбрана в BIOS и установлена (иначе null — исходная). */
    fun mesaVersion(context: Context): String? =
        if (SystemSettings(context).get(SystemSettings.GPU_DRIVER) == 1 && mesaNewInstalled(context)) MESA_NEW else null

    /**
     * Turnip (libvulkan_freedreno.so) и Zink (libGL.so.1.7.0) лежат на своих обычных местах;
     * исходные из пакета ядра сохраняются в aleksos-mesa-orig, выбранный набор копируется поверх.
     */
    private fun applyGraphicsDriver(context: Context, rootfs: File) {
        val lib = File(rootfs, LIB64)
        val orig = File(lib, "aleksos-mesa-orig")
        if (!orig.isDirectory) {
            orig.mkdirs()
            for (name in MESA_FILES) File(lib, name).takeIf { it.isFile }?.copyTo(File(orig, name), overwrite = true)
        }
        val ver = mesaVersion(context)
        // в метке — сборка пакета: новая сборка той же версии Mesa тоже копируется поверх
        val want = if (ver != null) "mesa-$MESA_PACKAGE" else "orig"
        val marker = File(lib, "aleksos-mesa.txt")
        if (marker.isFile && marker.readText() == want) return
        val src = if (ver != null) File(lib, "aleksos-mesa-$ver") else orig
        for (name in MESA_FILES) {
            val from = File(src, name)
            if (!from.isFile) continue
            val to = File(lib, name)
            from.copyTo(to, overwrite = true)
            Os.chmod(to.path, 493)
        }
        marker.writeText(want)
        writeLog("Графика: ${graphicsName(context)}")
    }

    // ---------- DirectX для игр: DXVK (DirectX 9–11 → Vulkan) и VKD3D (DirectX 12 → Vulkan) ----------

    private val DX_DLLS = listOf("d3d9.dll", "d3d10core.dll", "d3d11.dll", "dxgi.dll", "d3d12.dll", "d3d12core.dll")

    /** Включён ли DXVK в BIOS (иначе — WineD3D, встроенный в Wine). */
    fun dxvkEnabled(context: Context) = SystemSettings(context).get(SystemSettings.DIRECTX) == 0

    /**
     * Кладём библиотеки DXVK/VKD3D в system32/syswow64 (как Winlator) или возвращаем библиотеки Wine.
     * Оригиналы Wine сохраняются один раз в windows/aleksos-wine-dlls.
     */
    private fun applyDirectX(context: Context, rootfs: File) {
        val dxvk = dxvkEnabled(context)
        val windows = File(rootfs, "home/xuser/.wine/drive_c/windows")
        val marker = File(windows, "aleksos-directx.txt")
        val want = if (dxvk) "dxvk" else "wined3d"
        if (marker.isFile && marker.readText().trim() == want) return
        val backup = File(windows, "aleksos-wine-dlls")
        val wrapper = File(EngineManager.engineDir(context), "dxwrapper")
        for (arch in listOf("system32", "syswow64")) {
            val dir = File(windows, arch)
            val saved = File(backup, arch).apply { mkdirs() }
            for (dll in DX_DLLS) {
                val current = File(dir, dll)
                val orig = File(saved, dll)
                if (!orig.exists() && current.isFile && !marker.isFile) current.copyTo(orig)
                if (dxvk) {
                    val src = listOf(File(wrapper, "dxvk/$arch/$dll"), File(wrapper, "vkd3d/$arch/$dll")).firstOrNull { it.isFile }
                    if (src != null) src.copyTo(current, overwrite = true)
                } else if (orig.isFile) {
                    orig.copyTo(current, overwrite = true)
                }
            }
        }
        marker.writeText(want)
        writeLog("DirectX: $want")
    }

    /** Переменные для DXVK/VKD3D и ограничение кадров из BIOS. */
    private fun directXEnv(context: Context, env: EnvVars) {
        if (!dxvkEnabled(context)) return
        env.put("WINEDLLOVERRIDES", "d3d9,d3d10core,d3d11,dxgi,d3d12,d3d12core=n,b")
        // info: в журнал попадает видеочип (Turnip или программный) и ошибки DirectX
        env.put("DXVK_LOG_LEVEL", "info")
        env.put("DXVK_LOG_PATH", "none")
        env.put("VKD3D_FEATURE_LEVEL", "12_1")
        env.put("DXVK_STATE_CACHE_PATH", "/home/xuser/.cache")
        val fps = when (SystemSettings(context).get(SystemSettings.FPS_LIMIT)) { 1 -> 30; 2 -> 60; else -> 0 }
        val conf = File(EngineManager.rootfsDir(context), "home/xuser/.config/dxvk.conf")
        runCatching {
            File(EngineManager.rootfsDir(context), "home/xuser/.cache").mkdirs()
            if (fps > 0) {
                conf.parentFile?.mkdirs()
                conf.writeText("dxgi.maxFrameRate = $fps\nd3d9.maxFrameRate = $fps\n")
                env.put("DXVK_CONFIG_FILE", "/home/xuser/.config/dxvk.conf")
            } else conf.delete()
        }
    }

    fun hasRussianLocale(context: Context) =
        File(EngineManager.rootfsDir(context), "usr/lib/locale/$RU_LOCALE/LC_CTYPE").isFile

    private fun copyIfMissing(src: File, dst: File) {
        if (!dst.exists() && src.isFile) runCatching { src.copyTo(dst) }
    }

    /** Процессоры Snapdragon с видеочипом Adreno 6xx (для них «sysmem» не нужен — он медленнее). */
    private fun isAdreno6xx(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) return false
        val soc = android.os.Build.SOC_MODEL.uppercase()
        return soc in setOf("SM8150", "SM8250", "SM8350", "SM7125", "SM7150", "SM7225", "SM7250",
            "SM7325", "SM6115", "SM6125", "SM6225", "SM6350", "SM6375")
    }

    /** Переменные окружения Wine (графика, синхронизация, отладка). */
    fun envVars(context: Context): EnvVars {
        val env = EnvVars()
        env.put("WINEPREFIX", WINEPREFIX)
        // numpy/OpenBLAS при загрузке создаёт поток на каждое ядро — под Box64 это зависает без ошибок
        // (Layerforge стоял на «Загружаю 3D-движок»). Один поток — надёжно, для телефона достаточно.
        env.put("OPENBLAS_NUM_THREADS", "1")
        env.put("OMP_NUM_THREADS", "1")
        // «Подробный журнал» (BIOS → Kernel): каждая загруженная DLL и исключения — видно, где программа застряла
        // «Графика»: вызовы OpenGL (wgl) и сообщения самой программы (OutputDebugString — так пишет, например, Qt)
        env.put("WINEDEBUG", when (SystemSettings(context).get(SystemSettings.LOG_DETAIL)) {
            1 -> "fixme-all,+loaddll,+seh"
            2 -> "fixme-all,+wgl,+debugstr"
            else -> "fixme-all"
        })
        // Русский язык и кодировка Windows-1251 (если русская локаль установлена)
        val locale = if (hasRussianLocale(context)) RU_LOCALE else "en_US.utf8"
        env.put("LC_ALL", locale)
        env.put("LANG", locale)
        env.put("WINEESYNC", "1")
        if (usePulseAudio(context)) {
            env.put("PULSE_SERVER", UnixSocketConfig.PULSE_SERVER_PATH)
            env.put("PULSE_LATENCY_MSEC", "60")
        } else {
            env.put("ANDROID_ALSA_SERVER", UnixSocketConfig.ALSA_SERVER_PATH)
            env.put("ANDROID_ASERVER_USE_SHM", "true")
        }
        env.put("MESA_DEBUG", "silent")
        env.put("MESA_NO_ERROR", "1")
        env.put("MESA_SHADER_CACHE_DISABLE", "false")
        env.put("MESA_SHADER_CACHE_MAX_SIZE", "512MB")
        env.put("mesa_glthread", "true")
        env.put("GALLIUM_DRIVER", "zink")
        env.put("ZINK_DESCRIPTORS", "lazy")
        env.put("ZINK_DEBUG", "compact")
        // Adreno 7xx (SD 8 Gen 1/2/3): режим «sysmem», как в Winlator, иначе Turnip рисует кадр кусками
        env.put("TU_DEBUG", if (isAdreno6xx()) "noconform" else "noconform,sysmem")
        env.put("TU_OVERRIDE_HEAP_SIZE", "4096")
        if (SystemSettings(context).get(SystemSettings.PRESENT) == 1) {
            env.put("MESA_VK_WSI_PRESENT_MODE", "mailbox")
        } else {
            // как «DRI3 выкл» в Winlator: кадр передаётся через общую память целиком (надёжнее)
            env.put("MESA_VK_WSI_PRESENT_MODE", "immediate")
            env.put("MESA_VK_WSI_DEBUG", "sw")
        }
        env.put("vblank_mode", "0")
        directXEnv(context, env)
        // новая версия Box64: включаем перевод AVX/AVX2
        if (box64Version(context) != null) env.put("BOX64_AVX", "2")
        return env
    }

    /** Настройки Box64 из BIOS («Режим Box64»), значения — как пресеты Winlator. */
    fun box64EnvVars(context: Context): EnvVars {
        val env = EnvVars()
        when (SystemSettings(context).get(SystemSettings.BOX64)) {
            0 -> { // Быстрее
                env.put("BOX64_DYNAREC_SAFEFLAGS", "1"); env.put("BOX64_DYNAREC_FASTNAN", "1")
                env.put("BOX64_DYNAREC_FASTROUND", "1"); env.put("BOX64_DYNAREC_X87DOUBLE", "0")
                env.put("BOX64_DYNAREC_BIGBLOCK", "3"); env.put("BOX64_DYNAREC_STRONGMEM", "0")
                env.put("BOX64_DYNAREC_FORWARD", "512"); env.put("BOX64_DYNAREC_CALLRET", "1")
                env.put("BOX64_DYNAREC_WAIT", "1")
            }
            2 -> { // Стабильнее
                env.put("BOX64_DYNAREC_SAFEFLAGS", "2"); env.put("BOX64_DYNAREC_FASTNAN", "0")
                env.put("BOX64_DYNAREC_FASTROUND", "0"); env.put("BOX64_DYNAREC_X87DOUBLE", "1")
                env.put("BOX64_DYNAREC_BIGBLOCK", "0"); env.put("BOX64_DYNAREC_STRONGMEM", "2")
                env.put("BOX64_DYNAREC_FORWARD", "128"); env.put("BOX64_DYNAREC_CALLRET", "0")
                env.put("BOX64_DYNAREC_WAIT", "0")
            }
            else -> { // Сбалансированно (как «Совместимость» в Winlator)
                env.put("BOX64_DYNAREC_SAFEFLAGS", "2"); env.put("BOX64_DYNAREC_FASTNAN", "0")
                env.put("BOX64_DYNAREC_FASTROUND", "0"); env.put("BOX64_DYNAREC_X87DOUBLE", "1")
                env.put("BOX64_DYNAREC_BIGBLOCK", "0"); env.put("BOX64_DYNAREC_STRONGMEM", "1")
                env.put("BOX64_DYNAREC_FORWARD", "128"); env.put("BOX64_DYNAREC_CALLRET", "0")
                env.put("BOX64_DYNAREC_WAIT", "1")
            }
        }
        return env
    }

    /**
     * Путь Android → путь Windows. Файлы из папки AleksOS — на диске D:, остальное — через Z:.
     * Пробелы экранируются «\ », так команду понимает запуск через proot.
     */
    fun toWindowsPath(file: File, context: Context? = null): String {
        val path = file.absolutePath
        val aleksos = FileOps.aleksosDir.absolutePath
        val storage = FileOps.storageRoot.absolutePath
        val driveC = context?.let { driveC(it).absolutePath }
        val rootfs = context?.let { EngineManager.rootfsDir(it).absolutePath }
        fun under(root: String) = path == root || path.startsWith("$root/")
        val (drive, rest) = when {
            driveC != null && under(driveC) -> "C:" to path.removePrefix(driveC)
            under(aleksos) -> "D:" to path.removePrefix(aleksos)
            under(storage) -> "E:" to path.removePrefix(storage)
            rootfs != null && under(rootfs) -> "Z:" to path.removePrefix(rootfs)
            else -> "Z:" to path
        }
        return drive + rest.replace('/', '\\').ifEmpty { "\\" }
    }

    fun driveC(context: Context) = File(EngineManager.rootfsDir(context), "home/xuser/.wine/drive_c")

    /**
     * Путь Windows («C:\Program Files\Игра\game.exe») → файл на телефоне. Регистр букв в Windows
     * не важен, поэтому каждую папку ищем без учёта регистра. null — диск неизвестен.
     */
    fun fromWindowsPath(context: Context, winPath: String): File? {
        val p = winPath.trim().trim('"')
        if (p.length < 2 || p[1] != ':') return null
        val letter = p[0].lowercaseChar()
        val rootfs = EngineManager.rootfsDir(context)
        val root: File = when (letter) {
            'c' -> driveC(context)
            'd' -> FileOps.aleksosDir
            'e' -> FileOps.storageRoot
            'z' -> rootfs
            else -> {
                val link = File(rootfs, "home/xuser/.wine/dosdevices/$letter:")
                val target = runCatching { Os.readlink(link.path) }.getOrNull() ?: return null
                if (target.startsWith("/")) File(target) else File(link.parentFile, target)
            }
        }
        var cur = root
        for (part in p.substring(2).split('\\', '/').filter { it.isNotEmpty() && it != "." }) {
            val exact = File(cur, part)
            cur = if (exact.exists()) exact
            else cur.listFiles()?.firstOrNull { it.name.equals(part, ignoreCase = true) } ?: exact
        }
        // Z:\storage\emulated\0\… — это память телефона, а не папка внутри движка
        if (letter == 'z' && !cur.exists()) {
            val direct = File(p.substring(2).replace('\\', '/'))
            if (direct.exists()) return direct
        }
        return cur
    }

    fun escape(arg: String) = arg.replace(" ", "\\ ")

    /**
     * Команда в форме для proot («start /max /d D:\Мои\ игры game.exe») → что запускать и аргументы
     * для ShellExecute внутри Wine: экранирование «\ » снимается, слова с пробелами берутся в кавычки.
     */
    fun toExec(command: String): Pair<String, String> {
        val tokens = ArrayList<String>()
        val cur = StringBuilder()
        var i = 0
        while (i < command.length) {
            val c = command[i]
            if (c == '\\' && i + 1 < command.length && command[i + 1] == ' ') { cur.append(' '); i += 2; continue }
            if (c == ' ') { if (cur.isNotEmpty()) tokens += cur.toString(); cur.clear() } else cur.append(c)
            i++
        }
        if (cur.isNotEmpty()) tokens += cur.toString()
        fun quote(t: String) = if (' ' in t && !t.startsWith("\"")) "\"$t\"" else t
        val file = tokens.firstOrNull() ?: return "" to ""
        return file to tokens.drop(1).joinToString(" ") { quote(it) }
    }

    private var nextShortDrive = 0
    private const val SHORT_DRIVES = "mnopqrstuvwxy"

    /**
     * Длинный путь к программе не помещается в команду для Wine — даём её папке
     * свою букву диска (M:…Y:, по кругу) и запускаем оттуда.
     */
    fun mapShortDrive(context: Context, dir: File): String {
        val letter = synchronized(this) { SHORT_DRIVES[nextShortDrive++ % SHORT_DRIVES.length] }
        val dosdevices = File(EngineManager.rootfsDir(context), "home/xuser/.wine/dosdevices")
        link(dir.absolutePath, File(dosdevices, "$letter:"))
        return "${letter.uppercaseChar()}:"
    }
}
