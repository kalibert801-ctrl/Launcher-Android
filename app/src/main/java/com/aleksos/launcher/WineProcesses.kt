package com.aleksos.launcher

import android.os.Process
import java.io.File

/**
 * Процессы Windows Kernel (proot, Box64, Wine, PulseAudio) — это дочерние процессы AleksOS.
 *
 * Зачем это нужно:
 * • proot, если его «убить» (SIGKILL), не успевает завершить программы внутри себя: они остаются
 *   работать «вслепую» (без proot у них не открываются файлы), занимают память, держат порт
 *   winhandler и мешают следующему запуску Windows;
 * • Wine записывает реестр на диск только раз в 30 секунд и при нормальном выходе — после «убийства»
 *   пропадали последние изменения: то, что записали установщики программ и компонентов.
 * Поэтому при закрытии окна Windows сначала просим wineserver сохранить реестр и выйти (SIGTERM),
 * а потом убираем всё, что осталось.
 */
object WineProcesses {

    class Proc(val pid: Int, val args: List<String>)

    private val uidRegex = Regex("^Uid:\\s+(\\d+)", RegexOption.MULTILINE)
    private val stateRegex = Regex("^State:\\s+(\\S)", RegexOption.MULTILINE)

    /** Все живые процессы AleksOS, кроме самого лаунчера (Android показывает приложению только его процессы). */
    fun list(): List<Proc> {
        val myPid = Process.myPid()
        val myUid = Process.myUid()
        val result = ArrayList<Proc>()
        for (dir in File("/proc").listFiles() ?: return result) {
            val pid = dir.name.toIntOrNull() ?: continue
            if (pid == myPid) continue
            val status = runCatching { File(dir, "status").readText() }.getOrNull() ?: continue
            if (uidRegex.find(status)?.groupValues?.get(1)?.toIntOrNull() != myUid) continue
            if (stateRegex.find(status)?.groupValues?.get(1) == "Z") continue   // уже завершился
            val args = runCatching { File(dir, "cmdline").readBytes() }.getOrNull()
                ?.let { String(it, Charsets.UTF_8).split('\u0000').filter(String::isNotEmpty) }.orEmpty()
            result += Proc(pid, args)
        }
        return result
    }

    private fun alive(pid: Int): Boolean {
        val status = runCatching { File("/proc/$pid/status").readText() }.getOrNull() ?: return false
        return stateRegex.find(status)?.groupValues?.get(1) != "Z"
    }

    /** wineserver внутри proot: в командной строке «box64 /opt/wine/bin/wineserver». */
    private fun wineservers() = list().filter { p ->
        p.args.firstOrNull()?.endsWith("libproot.so") != true &&
            p.args.any { it == "wineserver" || it.endsWith("/wineserver") }
    }

    /**
     * Попросить wineserver сохранить реестр и выйти (SIGTERM → flush_registry → exit), пока proot ещё
     * работает и файлы доступны. После этого программы Wine тоже завершаются сами.
     * Возвращает, за сколько миллисекунд он вышел (-1 — wineserver не запущен, -2 — не вышел за timeoutMs).
     */
    fun stopWineserver(timeoutMs: Long): Long {
        val servers = wineservers()
        if (servers.isEmpty()) return -1
        val start = System.currentTimeMillis()
        servers.forEach { runCatching { Process.sendSignal(it.pid, 15) } }   // SIGTERM
        while (servers.any { alive(it.pid) }) {
            if (System.currentTimeMillis() - start > timeoutMs) return -2
            Thread.sleep(100)
        }
        return System.currentTimeMillis() - start
    }

    /** Убрать все оставшиеся процессы ядра. Возвращает, сколько их было. */
    fun killAll(): Int {
        val left = list()
        if (left.isEmpty()) return 0
        left.forEach { runCatching { Process.killProcess(it.pid) } }
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < 2000 && left.any { alive(it.pid) }) Thread.sleep(50)
        return left.size
    }

    // ---------- Один сеанс Windows за раз ----------

    private val lock = Object()
    private var stopping = 0

    /** Сеанс Windows начал закрываться (вызывать сразу, в главном потоке). */
    fun beginStop() = synchronized(lock) { stopping++ }

    fun endStop() = synchronized(lock) { stopping--; lock.notifyAll() }

    /** Подождать, пока закроется прошлый сеанс Windows (не дольше timeoutMs). */
    fun awaitStopped(timeoutMs: Long) {
        val end = System.currentTimeMillis() + timeoutMs
        synchronized(lock) {
            while (stopping > 0) {
                val left = end - System.currentTimeMillis()
                if (left <= 0) return
                lock.wait(left)
            }
        }
    }
}
