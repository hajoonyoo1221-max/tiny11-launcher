package com.example.tiny11

import android.content.Context
import android.content.res.AssetManager
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Date

/** QEMU 파일 위치, 실행 옵션, 실행/종료를 맡는다. */
object QemuManager {
    const val VNC_PORT = 5900
    const val MONITOR_PORT = 4444
    const val DISK_BYTES = 40L shl 30   // 40GB (빈 공간은 실제로 차지하지 않음)

    // ---------- 파일 위치 ----------
    fun qemuBinary(ctx: Context) = File(ctx.applicationInfo.nativeLibraryDir, "libqemu.so")
    fun hasQemu(ctx: Context) = qemuBinary(ctx).exists()
    fun hasFirmwareAssets(ctx: Context): Boolean =
        ctx.assets.list("qemu")?.contains("bios-256k.bin") == true

    fun vmDir(ctx: Context) = File(ctx.filesDir, "vm").apply { mkdirs() }
    fun diskFile(ctx: Context) = File(vmDir(ctx), "tiny11.img")
    fun fwDir(ctx: Context) = File(ctx.filesDir, "qemu")
    fun logFile(ctx: Context) = File(vmDir(ctx), "qemu.log")
    private fun bootConfig(ctx: Context) = File(vmDir(ctx), "boot.cfg")

    /** 앱이 받은 ISO 가 저장되는 곳 (Android/data/com.example.tiny11/files) */
    fun isoDir(ctx: Context): File = ctx.getExternalFilesDir(null) ?: ctx.filesDir
    fun downloadTarget(ctx: Context, r: Win11Release) = File(isoDir(ctx), r.fileName)

    /** 이 버전에 쓸 ISO. Download 폴더에서 고른 파일이 있으면 그것을, 없으면 앱이 받은 파일. */
    fun isoFor(ctx: Context, r: Win11Release): File {
        val custom = Prefs.get(ctx).getString(Prefs.ISO_PATH + r.id, null)?.let(::File)
        if (custom != null && custom.isFile) return custom
        return downloadTarget(ctx, r)
    }

    // ---------- 준비 ----------
    /** assets/qemu 의 펌웨어를 앱 저장소로 복사 (앱이 바뀌었을 때만). */
    fun extractFirmware(ctx: Context, onProgress: (Float) -> Unit = {}) {
        if (!hasFirmwareAssets(ctx)) throw IOException(
            "QEMU 펌웨어(assets/qemu)가 앱에 없습니다. PC 에서 get_qemu.py 를 실행한 뒤 다시 빌드하세요."
        )
        val dir = fwDir(ctx)
        val stamp = File(dir, ".stamp")
        val ver = ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime.toString()
        if (stamp.isFile && stamp.readText() == ver) { onProgress(1f); return }
        dir.deleteRecursively()
        val files = ArrayList<String>()
        listAssets(ctx.assets, "qemu", files)
        files.forEachIndexed { i, path ->
            val out = File(ctx.filesDir, path)
            out.parentFile?.mkdirs()
            ctx.assets.open(path).use { inp -> out.outputStream().use { inp.copyTo(it) } }
            onProgress((i + 1f) / files.size)
        }
        stamp.writeText(ver)
    }

    private fun listAssets(am: AssetManager, path: String, out: MutableList<String>) {
        val kids = am.list(path) ?: emptyArray()
        if (kids.isEmpty()) out.add(path) else kids.forEach { listAssets(am, "$path/$it", out) }
    }

    /** 40GB 가상 디스크(빈 파일)를 만든다. 이미 있으면 그대로 둔다. */
    fun ensureDisk(ctx: Context) {
        val f = diskFile(ctx)
        if (f.exists()) return
        val free = ctx.filesDir.usableSpace
        if (free < (12L shl 30)) throw IOException(
            "저장 공간이 부족합니다 (남은 공간 %.1fGB). Windows 설치에 15GB 이상 필요합니다.".format(free / 1e9)
        )
        RandomAccessFile(f, "rw").use { it.setLength(DISK_BYTES) }
    }

    // ---------- 실행 옵션 ----------
    fun buildArgs(ctx: Context, mode: Vm.Mode, iso: File?, profile: DriverProfile): List<String> {
        val a = mutableListOf(
            "-L", fwDir(ctx).absolutePath,
            "-name", "Tiny11",
            "-M", "pc",
            "-accel", "tcg,thread=multi,tb-size=512",
            "-cpu", "qemu64,+ssse3,+sse4.1,+sse4.2,+popcnt,+cx16",
            "-smp", profile.cores().toString(),
            "-m", profile.ramMb(ctx).toString(),
            "-rtc", "base=localtime",
            "-drive", "file=${diskFile(ctx).absolutePath},format=raw,if=ide,index=0,media=disk,cache=writeback",
            "-vga", "std",
            "-display", "none",
            "-vnc", "127.0.0.1:${VNC_PORT - 5900}",
            "-usb", "-device", "usb-tablet",
            "-nic", "user,model=e1000",
            "-monitor", "tcp:127.0.0.1:$MONITOR_PORT,server=on,wait=off",
        )
        if (mode == Vm.Mode.INSTALL) {
            require(iso != null)
            a += listOf("-drive", "file=${iso.absolutePath},media=cdrom,if=ide,index=2")
            // 처음 한 번은 ISO 로, 설치 중 재부팅부터는 디스크로 부팅
            a += listOf("-boot", "order=c,once=d")
        } else {
            a += listOf("-boot", "c")
        }
        return a
    }

    /** "설치 파일 쓰기": 부팅에 쓸 실행 옵션을 파일로 저장 */
    fun writeBootConfig(ctx: Context, profile: DriverProfile) {
        bootConfig(ctx).writeText(buildArgs(ctx, Vm.Mode.BOOT, null, profile).joinToString("\n"))
    }

    fun readBootConfig(ctx: Context): List<String>? =
        bootConfig(ctx).takeIf { it.isFile }?.readLines()?.filter { it.isNotEmpty() }

    // ---------- 실행 / 종료 ----------
    fun start(ctx: Context, args: List<String>): Process {
        val bin = qemuBinary(ctx)
        if (!bin.exists()) throw IOException(
            "QEMU 실행 파일(libqemu.so)이 앱에 없습니다. PC 에서 get_qemu.py 를 실행한 뒤 다시 빌드하세요."
        )
        val log = logFile(ctx)
        log.writeText("=== ${Date()} ===\n${bin.name} ${args.joinToString(" ")}\n\n")
        val pb = ProcessBuilder(listOf(bin.absolutePath) + args)
            .directory(vmDir(ctx))
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(log))
        val env = pb.environment()
        env["LD_LIBRARY_PATH"] = ctx.applicationInfo.nativeLibraryDir
        env["TMPDIR"] = ctx.cacheDir.absolutePath
        env["HOME"] = ctx.filesDir.absolutePath
        return pb.start()
    }

    fun vncReady(): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", VNC_PORT), 500); true }
    } catch (e: IOException) { false }

    /** QEMU 모니터에 명령 보내기 (백그라운드 스레드에서 부를 것) */
    fun monitor(cmd: String): Boolean = try {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", MONITOR_PORT), 1000)
            s.getOutputStream().apply { write("$cmd\n".toByteArray()); flush() }
            Thread.sleep(300)
        }
        true
    } catch (e: Exception) { false }

    /** Windows 에 전원 버튼 신호 (정상 종료) */
    fun powerdown() { monitor("system_powerdown") }

    /** 강제 종료 */
    fun kill() {
        monitor("quit")
        Thread.sleep(2000)
        Vm.process?.let { if (it.isAlive) it.destroy() }
    }

    fun logTail(ctx: Context, lines: Int = 12): String = try {
        logFile(ctx).readLines().filter { it.isNotBlank() }.takeLast(lines).joinToString("\n")
    } catch (e: IOException) { "" }
}
