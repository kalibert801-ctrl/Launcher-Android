package com.aleksos.launcher

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.TextView
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread

/**
 * «Компоненты Windows»: библиотеки, которых нет в Wine (MFC42, d3dx9, DirectSound…).
 * Наборы DLL собирает GitHub (.github/workflows/components.yml, Release components-N);
 * Visual C++, .NET (Wine Mono), Gecko, PhysX ставятся официальными установщиками внутри Wine.
 */
object WindowsComponents {

    const val VERSION = 2
    private const val REPO = "https://github.com/kalibert801-ctrl/Launcher-Android/releases/download"
    private val MANIFEST = "$REPO/components-$VERSION/components-$VERSION.json"

    /** Один файл установщика (Microsoft, NVIDIA, Wine), который запускается внутри Windows. */
    class Step(val file: String, val url: String, val size: Long, val sha256: String, val args: String)

    class Component(
        val id: String, val name: String, val description: String,
        val url: String, val size: Long, val sha256: String, val dlls: List<String>,
        /** Куда распаковывать набор: в папку Windows (по умолчанию) или в корень Linux-окружения. */
        val intoRootfs: Boolean = false,
        /** Установщики вместо набора DLL: запускаются по очереди в Windows (через .bat). */
        val steps: List<Step> = emptyList(),
    ) {
        val isInstaller get() = steps.isNotEmpty()
    }

    private fun installer(id: String, name: String, description: String, dlls: List<String>, vararg steps: Step) =
        Component(id, name, description, "", steps.sumOf { it.size }, "", dlls, steps = steps.toList())

    private const val MS = "https://download.microsoft.com/download"

    /** Официальные установщики (адреса и контрольные суммы — как в winetricks). */
    private val INSTALLERS = listOf(
        installer("winemono", ".NET Framework (Wine Mono)", "Нужен программам на .NET и XNA: лаунчерам игр, инди-играм, многим утилитам",
            emptyList(),
            // 9.0.0 — та версия, которую ждёт Wine 9.2 (иначе при обновлении Wine снова просит установить Mono)
            Step("wine-mono-9.0.0.msi", "https://dl.winehq.org/wine/wine-mono/9.0.0/wine-mono-9.0.0-x86.msi", 84583424L,
                "79f6c43100675566c112f4199b9ea7b944d338164b34bd91fa11b0b0a414e1c4", "/qb")),
        installer("gecko", "Wine Gecko (встроенный браузер)", "Нужен установщикам и программам, которые показывают веб-страницы и справку",
            emptyList(),
            Step("gecko_x86.msi", "https://dl.winehq.org/wine/wine-gecko/2.47.4/wine-gecko-2.47.4-x86.msi", 55187968L,
                "26cecc47706b091908f7f814bddb074c61beb8063318e9efc5a7f789857793d6", "/qb"),
            Step("gecko_x64.msi", "https://dl.winehq.org/wine/wine-gecko/2.47.4/wine-gecko-2.47.4-x86_64.msi", 53898752L,
                "e590b7d988a32d6aa4cf1d8aa3aa3d33766fdd4cf4c89c2dcc2095ecb28d066f", "/qb")),
        installer("vcrun2005", "Visual C++ 2005", "Нужен играм и программам 2005–2008 годов (часто — моды GTA)",
            listOf("atl80", "msvcm80", "msvcp80", "msvcr80", "vcomp"),
            Step("vcrun2005_x86.exe", "$MS/8/B/4/8B42259F-5D70-43F4-AC2E-4B208FD8D66A/vcredist_x86.EXE", 2710520L,
                "8648c5fc29c44b9112fe52f9a33f80e7fc42d10f3b5b42b2121542a13e44adfd", "/q"),
            Step("vcrun2005_x64.exe", "$MS/8/B/4/8B42259F-5D70-43F4-AC2E-4B208FD8D66A/vcredist_x64.EXE", 3179000L,
                "4487570bd86e2e1aac29db2a1d0a91eb63361fcaac570808eb327cd4e0e2240d", "/q")),
        installer("vcrun2008", "Visual C++ 2008", "Нужен играм и программам 2008–2010 годов",
            listOf("atl90", "msvcm90", "msvcp90", "msvcr90", "vcomp90"),
            Step("vcrun2008_x86.exe", "$MS/5/D/8/5D8C65CB-C849-4025-8E95-C3966CAFD8AE/vcredist_x86.exe", 4483040L,
                "8742bcbf24ef328a72d2a27b693cc7071e38d3bb4b9b44dec42aa3d2c8d61d92", "/q"),
            Step("vcrun2008_x64.exe", "$MS/5/D/8/5D8C65CB-C849-4025-8E95-C3966CAFD8AE/vcredist_x64.exe", 5211080L,
                "c5e273a4a16ab4d5471e91c7477719a2f45ddadb76c7f98a38fa5074a6838654", "/q")),
        installer("vcrun2012", "Visual C++ 2012", "Нужен играм и программам 2012–2014 годов",
            listOf("atl110", "msvcp110", "msvcr110", "vcomp110"),
            Step("vcrun2012_x86.exe", "$MS/1/6/B/16B06F60-3B20-4FF2-B699-5E9B7962F9AE/VSU_4/vcredist_x86.exe", 6554576L,
                "b924ad8062eaf4e70437c8be50fa612162795ff0839479546ce907ffa8d6e386", "/passive /norestart"),
            Step("vcrun2012_x64.exe", "$MS/1/6/B/16B06F60-3B20-4FF2-B699-5E9B7962F9AE/VSU_4/vcredist_x64.exe", 7186992L,
                "681be3e5ba9fd3da02c09d7e565adfa078640ed66a0d58583efad2c1e3cc4064", "/passive /norestart")),
        installer("vcrun2013", "Visual C++ 2013", "Нужен играм и программам 2013–2016 годов",
            listOf("atl120", "msvcp120", "msvcr120", "vcomp120"),
            Step("vcrun2013_x86.exe", "$MS/0/5/6/056dcda9-d667-4e27-8001-8a0c6971d6b1/vcredist_x86.exe", 6510544L,
                "89f4e593ea5541d1c53f983923124f9fd061a1c0c967339109e375c661573c17", "/passive /norestart"),
            Step("vcrun2013_x64.exe", "$MS/0/5/6/056dcda9-d667-4e27-8001-8a0c6971d6b1/vcredist_x64.exe", 7201032L,
                "20e2645b7cd5873b1fa3462b99a665ac8d6e14aae83ded9d875fea35ffdd7d7e", "/passive /norestart")),
        installer("vcrun2022", "Visual C++ 2015–2022", "Нужен большинству игр и программ после 2015 года",
            listOf("concrt140", "msvcp140", "msvcp140_1", "msvcp140_2", "vcamp140", "vcomp140", "vcruntime140", "vcruntime140_1"),
            Step("vcrun2022_x86.exe", "https://aka.ms/vs/17/release/vc_redist.x86.exe", 14L shl 20, "", "/passive /norestart"),
            Step("vcrun2022_x64.exe", "https://aka.ms/vs/17/release/vc_redist.x64.exe", 25L shl 20, "", "/passive /norestart")),
        installer("physx", "NVIDIA PhysX", "Физика в играх 2008–2013 годов (Mafia II, Metro, Mirror's Edge и др.)",
            emptyList(),
            // «Legacy» .msi: новый установщик 9.23 (NVI2) под Wine зависает на «Processing Package Display.PhysX»
            Step("physx_legacy.msi", "https://us.download.nvidia.com/Windows/9.13.1220/PhysX-9.13.1220-SystemSoftware.msi", 41177600L,
                "573d34d13c3cf7ddd41f232ac17752b3f55521f5b2c17146ee1a1de9d1333fb6", "/qb")),
    )

    /** Для экрана загрузки: все библиотеки Windows (короткое имя → установлена ли). */
    private val BOOT_NAMES = listOf(
        "winemono" to ".NET (Wine Mono)", "gecko" to "Wine Gecko",
        "vcrun6" to "Visual C++ 6", "vcrun2005" to "Visual C++ 2005", "vcrun2008" to "Visual C++ 2008",
        "vcrun2010" to "Visual C++ 2010", "vcrun2012" to "Visual C++ 2012", "vcrun2013" to "Visual C++ 2013",
        "vcrun2022" to "Visual C++ 2015-22", "direct3d" to "DirectX 9-11 (d3dx)", "directsound" to "DirectSound",
        "directmusic" to "DirectMusic", "directshow" to "DirectShow", "directplay" to "DirectPlay",
        "wmdecoder" to "Windows Media", "openal" to "OpenAL", "physx" to "NVIDIA PhysX", "icu" to "ICU (Qt 6)",
    )

    fun bootStatus(context: Context): List<Pair<String, Boolean>> =
        BOOT_NAMES.map { (id, name) -> name to runCatching { isInstalled(context, id) }.getOrDefault(false) }

    /** Это не библиотеки Windows, а другие версии частей ядра — «Установить всё» их не трогает. */
    private val ENGINE_PARTS = setOf("box64new", "mesanew")

    private fun prefs(context: Context) = context.getSharedPreferences("windows_components", Context.MODE_PRIVATE)
    fun isInstalled(context: Context, id: String): Boolean {
        // то, что ставит установщик Microsoft/Wine, проверяем по настоящим файлам
        val windows = File(WineRuntime.driveC(context), "windows")
        fun both(name: String) = isNative(File(windows, "syswow64/$name")) && isNative(File(windows, "system32/$name"))
        return when (id) {
            "winemono" -> File(windows, "mono/mono-2.0").isDirectory
            "gecko" -> File(windows, "system32/gecko").isDirectory && File(windows, "syswow64/gecko").isDirectory
            "box64new" -> WineRuntime.box64NewInstalled(context)
            "mesanew" -> WineRuntime.mesaNewInstalled(context)
            "icu" -> File(windows, "system32/icuuc.dll").isFile
            "vcrun2005" -> sxsNative(windows, "microsoft.vc80.crt", "msvcr80.dll")
            // CRT 2008 у Wine своя той же версии (9.0.30729.6161) — установщик её не заменяет; MFC в Wine нет — по ней и проверяем
            "vcrun2008" -> sxsNative(windows, "microsoft.vc90.mfc", "mfc90.dll")
            "vcrun2012" -> both("msvcp110.dll")
            "vcrun2013" -> both("msvcp120.dll")
            "vcrun2022" -> both("msvcp140.dll")
            // PhysX кладёт PhysXLoader.dll в Program Files (x86)\NVIDIA Corporation\PhysX\Common и дописывает эту папку в PATH
            "physx" -> listOf("Program Files (x86)", "Program Files").any {
                File(WineRuntime.driveC(context), "$it/NVIDIA Corporation/PhysX/Common/PhysXLoader.dll").isFile
            } && systemRegContains(context, "PhysX\\\\Common")
            else -> prefs(context).getBoolean(id, false)
        }
    }

    /** Есть ли текст в реестре Windows (system.reg; «\» там записаны как «\\»). */
    private fun systemRegContains(context: Context, text: String): Boolean = runCatching {
        File(EngineManager.rootfsDir(context), "home/xuser/.wine/system.reg").bufferedReader().useLines { lines ->
            lines.any { it.contains(text, ignoreCase = true) }
        }
    }.getOrDefault(false)

    /** VC++ 2005/2008 кладут DLL в WinSxS; у Wine там свои заглушки — ищем настоящую 32- и 64-битную. */
    private fun sxsNative(windows: File, assembly: String, dll: String): Boolean {
        val dirs = File(windows, "winsxs").listFiles()?.filter { it.isDirectory && it.name.lowercase().contains(assembly) } ?: return false
        fun has(prefix: String) = dirs.any { it.name.lowercase().startsWith(prefix) && isNative(File(it, dll)) }
        return has("x86_") && has("amd64_")
    }

    /** Файл есть и это настоящая библиотека, а не встроенная заглушка Wine. */
    private fun isNative(dll: File): Boolean {
        if (!dll.isFile) return false
        val head = runCatching { ByteArray(0x80).also { b -> dll.inputStream().use { it.read(b) } } }.getOrNull() ?: return false
        return !String(head, Charsets.ISO_8859_1).contains("Wine builtin DLL")
    }

    private val main = Handler(Looper.getMainLooper())

    /** Показать список компонентов (из «Пуска»). */
    fun show(activity: Activity) {
        if (!EngineManager.isInstalled(activity)) {
            WindowsEngine.offerInstall(activity, "Компоненты ставятся в Windows Kernel — сначала установите его.")
            return
        }
        val wait = AosDialog(activity).title("Компоненты Windows").message("Получаю список компонентов…").show()
        thread {
            val list = runCatching { loadList() }
            main.post {
                wait.dismiss()
                if (activity.isFinishing) return@post
                list.onSuccess { showList(activity, INSTALLERS + it) }
                    .onFailure {
                        AosDialog(activity).title("Компоненты Windows")
                            .message("Не удалось получить список: ${it.message ?: it.javaClass.simpleName}\nПроверьте интернет.")
                            .button("OK", primary = true).show()
                    }
            }
        }
    }

    private fun showList(activity: Activity, list: List<Component>) {
        val missing = list.filter { it.id !in ENGINE_PARTS && !isInstalled(activity, it.id) }
        val all = if (missing.isEmpty()) "✓ Все библиотеки Windows установлены"
                  else "⬇ Установить всё нужное (${missing.size} шт., ${FileOps.formatSize(missing.sumOf { it.size })})"
        AosDialog(activity)
            .title("Компоненты Windows")
            .items(listOf(all) + list.map { c ->
                val mark = if (isInstalled(activity, c.id)) "✓ " else ""
                "$mark${c.name}  ·  ${c.description}  ·  ${FileOps.formatSize(c.size)}"
            }) { if (it == 0) confirmAll(activity, missing) else confirm(activity, list[it - 1]) }
            .show()
    }

    /** Нельзя менять DLL, пока работают Windows-программы. */
    private fun blockedByRunning(activity: Activity, title: String, list: List<Component>): Boolean {
        if (list.all { it.isInstaller } || WineActivity.runningTitle == null) return false
        AosDialog(activity).title(title)
            .message("Сначала закройте открытые Windows-программы (кнопка ✕ в их окне), потом ставьте компоненты.")
            .button("OK", primary = true).show()
        return true
    }

    private fun confirm(activity: Activity, c: Component) {
        if (blockedByRunning(activity, c.name, listOf(c))) return
        val again = isInstalled(activity, c.id)
        AosDialog(activity).title(c.name)
            .message("${c.description}.\n\nСкачать ${FileOps.formatSize(c.size)} и ${if (again) "установить заново" else "установить"}?")
            .button("Отмена")
            .button("Установить", primary = true) { install(activity, listOf(c)) }
            .show()
    }

    private fun confirmAll(activity: Activity, missing: List<Component>) {
        val title = "Установить всё"
        if (missing.isEmpty()) {
            AosDialog(activity).title(title).message("Все библиотеки Windows уже установлены ✔").button("OK", primary = true).show()
            return
        }
        if (blockedByRunning(activity, title, missing)) return
        AosDialog(activity).title(title)
            .message("Будет установлено:\n" + missing.joinToString("\n") { "• ${it.name}" } +
                "\n\nСкачать ${FileOps.formatSize(missing.sumOf { it.size })}. Нужен интернет (лучше Wi-Fi), займёт несколько минут.")
            .button("Отмена")
            .button("Установить", primary = true) { install(activity, missing) }
            .show()
    }

    private fun install(activity: Activity, list: List<Component>) {
        val title = list.singleOrNull()?.name ?: "Установка компонентов"
        val text = TextView(activity).apply {
            setTextColor(Ui.TEXT); textSize = 14f
            text = "Скачиваю…"
            setPadding(0, Ui.dp(activity, 8), 0, Ui.dp(activity, 8))
        }
        val dialog = AosDialog(activity).title(title).view(text).show()
        dialog.setCancelable(false)
        thread {
            val errors = mutableListOf<String>()
            val done = mutableListOf<Component>()
            val installers = mutableListOf<Component>()
            val dir = File(FileOps.programsDir, "Компоненты").apply { mkdirs() }
            for ((i, c) in list.withIndex()) {
                val head = if (list.size > 1) "(${i + 1} из ${list.size}) ${c.name}\n" else ""
                val progress: (Long) -> Unit = { n -> main.post { text.text = "${head}Скачиваю… ${FileOps.formatSize(n)}" } }
                runCatching {
                    if (c.isInstaller) {
                        for (s in c.steps) fetch(s.url, File(dir, s.file), s.sha256, progress)
                        setNativeOverrides(activity, c.dlls)
                        installers += c
                    } else {
                        val file = File(File(activity.cacheDir, "components").apply { mkdirs() }, "${c.id}.tar.gz")
                        fetch(c.url, file, c.sha256, progress)
                        main.post { text.text = "${head}Устанавливаю…" }
                        val target = if (c.intoRootfs) EngineManager.rootfsDir(activity) else File(WineRuntime.driveC(activity), "windows")
                        GZIPInputStream(file.inputStream().buffered()).use { TarExtractor(target) { false }.extract(it) {} }
                        if (c.id == "box64new") SystemSettings(activity).saveAll(mapOf(SystemSettings.BOX64_VERSION.key to 1))
                        if (c.id == "mesanew") SystemSettings(activity).saveAll(mapOf(SystemSettings.GPU_DRIVER.key to 1))
                        file.delete()
                        setNativeOverrides(activity, c.dlls)
                        done += c
                    }
                    prefs(activity).edit().putBoolean(c.id, true).apply()
                }.onFailure { errors += "${c.name}: ${it.message ?: it.javaClass.simpleName}" }
            }
            // установщики — по очереди в одном окне Windows (start /wait ждёт каждый)
            val bat = if (installers.isEmpty()) null else runCatching {
                File(dir, if (list.size == 1) "${list[0].id}.bat" else "aleksos-install.bat").also { f ->
                    // ход установки пишется в install-log.txt рядом (видно в «Этот телефон»)
                    val lines = listOf("@echo off", "cd /d \"%~dp0\"", "echo ---- start >> install-log.txt") +
                        installers.flatMap { c -> c.steps.flatMap { s -> listOf(
                            "echo %time% begin ${s.file} >> install-log.txt",
                            if (s.file.endsWith(".msi")) "start /wait msiexec /i ${s.file} ${s.args}" else "start /wait ${s.file} ${s.args}",
                            "echo %time% end ${s.file} code %errorlevel% >> install-log.txt") } } +
                        listOf("echo ---- done >> install-log.txt", "exit")
                    f.writeText(lines.joinToString("\r\n", postfix = "\r\n"), Charsets.US_ASCII)
                }
            }.onFailure { errors += "Установщики: ${it.message}" }.getOrNull()
            main.post {
                dialog.dismiss()
                val report = StringBuilder()
                if (done.isNotEmpty()) report.append(when {
                    list.size == 1 && done[0].id == "box64new" ->
                        "Box64 ${WineRuntime.BOX64_NEW} установлен ✔\n\nОн уже включён. Вернуть старую версию: BIOS → Kernel → «Версия Box64»."
                    list.size == 1 && done[0].id == "mesanew" ->
                        "Новая графика (Mesa ${WineRuntime.MESA_NEW}) установлена ✔\n\nОна уже включена. Вернуть старую: BIOS → Графика → «Графический драйвер»."
                    list.size == 1 -> "Компонент установлен ✔"
                    else -> "Установлено ✔\n" + done.joinToString("\n") { "• ${it.name}" }
                })
                if (bat != null) {
                    if (report.isNotEmpty()) report.append("\n\n")
                    report.append("Сейчас откроется окно Windows: там по очереди запустятся установщики (" +
                        installers.joinToString(", ") { it.name } + "). Ничего нажимать не нужно, это займёт несколько минут. " +
                        "Когда всё установится, окно Windows закроется само.")
                }
                if (errors.isNotEmpty()) {
                    if (report.isNotEmpty()) report.append("\n\n")
                    report.append("Не удалось:\n" + errors.joinToString("\n") { "• $it" } + "\nПроверьте интернет и попробуйте ещё раз.")
                }
                AosDialog(activity).title(title).message(report.toString())
                    .button("OK", primary = true) {
                        if (bat != null) WindowsEngine.runFile(activity, title, bat)
                    }.show()
            }
        }
    }

    /** Скачать файл (если такой уже скачан и сумма совпадает — не качать заново). */
    private fun fetch(url: String, file: File, sha: String, progress: (Long) -> Unit) {
        if (sha.isNotEmpty() && file.isFile && sha256(file) == sha) return
        download(url, file, progress)
        if (sha.isNotEmpty() && sha256(file) != sha) { file.delete(); error("файл повреждён при скачивании") }
    }

    private fun loadList(): List<Component> = loadBox64() + loadMesa() + loadIcu() + loadDlls()

    const val ICU_VERSION = "76.1"

    /** ICU «как в Windows» (icuuc.dll/icuin.dll) — нужен программам на Qt 6 / PySide6 (.github/workflows/icu.yml). */
    private fun loadIcu(): List<Component> = runCatching {
        val v = ICU_VERSION
        val o = JSONObject(httpText("$REPO/icu-$v/icu-$v.json"))
        listOf(Component("icu", "ICU $v (для программ на Qt 6)", "Без него программы на Qt 6 / PySide6 пишут «icuuc.dll not found» или «DLL load failed … QtWidgets»",
            o.getString("url"), o.getLong("size"), o.getString("sha256"), emptyList()))
    }.getOrDefault(emptyList())

    /** Новая графика: Turnip + Zink из Mesa (собирает .github/workflows/mesa.yml, Release mesa-<версия>). */
    private fun loadMesa(): List<Component> = runCatching {
        val p = WineRuntime.MESA_PACKAGE
        val o = JSONObject(httpText("$REPO/mesa-$p/mesa-$p.json"))
        listOf(Component("mesanew", "Графика Mesa ${WineRuntime.MESA_NEW} (Turnip + Zink)", "Новые драйверы видеочипа Adreno: лучше поддержка Adreno 7xx и OpenGL-игр",
            o.getString("url"), o.getLong("size"), o.getString("sha256"), emptyList(), intoRootfs = true))
    }.getOrDefault(emptyList())

    /** Новый Box64 (собирает .github/workflows/box64.yml, Release box64-<версия>). */
    private fun loadBox64(): List<Component> = runCatching {
        val v = WineRuntime.BOX64_NEW
        val o = JSONObject(httpText("$REPO/box64-$v/box64-$v.json"))
        listOf(Component("box64new", "Box64 $v (новые игры)", "Переводит AVX/AVX2 — без этого не запускаются многие игры после 2013 года",
            o.getString("url"), o.getLong("size"), o.getString("sha256"), emptyList(), intoRootfs = true))
    }.getOrDefault(emptyList())

    private fun loadDlls(): List<Component> {
        val json = JSONObject(httpText(MANIFEST))
        val arr = json.getJSONArray("components")
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val dlls = o.optJSONArray("dlls")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
            Component(o.getString("id"), o.getString("name"), o.getString("description"),
                o.getString("url"), o.getLong("size"), o.getString("sha256"), dlls)
        }
    }

    private fun open(url: String): HttpURLConnection {
        var u = url
        repeat(6) {
            val c = (URL(u).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000; readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "AleksOS-Launcher")
            }
            if (c.responseCode in 300..399) {
                u = URL(URL(u), c.getHeaderField("Location")).toString(); c.disconnect()
            } else {
                if (c.responseCode != 200) error("Сервер ответил ${c.responseCode}")
                return c
            }
        }
        error("Слишком много перенаправлений")
    }

    private fun httpText(url: String) = open(url).let { c -> try { c.inputStream.bufferedReader().readText() } finally { c.disconnect() } }

    private fun download(url: String, file: File, progress: (Long) -> Unit) {
        val c = open(url)
        try {
            c.inputStream.use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    var done = 0L
                    var last = 0L
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        out.write(buf, 0, n); done += n
                        val now = System.currentTimeMillis()
                        if (now - last > 300) { last = now; progress(done) }
                    }
                }
            }
        } finally { c.disconnect() }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** В реестре Wine: эти DLL брать сначала из папки Windows (native), потом встроенные. */
    private fun setNativeOverrides(context: Context, dlls: List<String>) {
        if (dlls.isEmpty()) return
        WineRuntime.setRegistryValues(context, "Software\\\\Wine\\\\DllOverrides",
            dlls.associate { "\"$it\"" to "\"native,builtin\"" })
    }
}
