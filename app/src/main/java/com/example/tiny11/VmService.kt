package com.example.tiny11

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import java.io.IOException
import kotlin.concurrent.thread

/**
 * ISO 다운로드와 QEMU 실행을 맡는 포그라운드 서비스.
 * 앱을 백그라운드로 보내도 다운로드와 VM 이 계속 돌아간다.
 */
class VmService : Service() {
    companion object {
        const val ACTION_INSTALL = "com.example.tiny11.INSTALL"
        const val ACTION_BOOT = "com.example.tiny11.BOOT"
        private const val CHANNEL = "vm"
        private const val NOTE_ID = 1

        fun send(ctx: Context, action: String) {
            ctx.startForegroundService(Intent(ctx, VmService::class.java).setAction(action))
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNote = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        if (Vm.busy) {
            startFg(note(Vm.detail.ifEmpty { "실행 중" }, null))
            return START_NOT_STICKY
        }
        startFg(note("준비 중...", -1f))
        val action = intent?.action
        Vm.phase = Vm.Phase.PREPARING
        Vm.progress = -1f
        Vm.detail = "준비 중..."
        Vm.lastError = null
        thread(name = "vm-work") {
            try {
                when (action) {
                    ACTION_INSTALL -> doInstall()
                    ACTION_BOOT -> doBoot()
                }
            } catch (e: Throwable) {
                Vm.lastError = e.message ?: e.toString()
            } finally {
                finish()
            }
        }
        return START_NOT_STICKY
    }

    // ---------- 설치 ----------
    private fun doInstall() {
        val r = Win11Release.selected(this)
        var iso = QemuManager.isoFor(this, r)
        if (!iso.exists()) {
            val dest = QemuManager.downloadTarget(this, r)
            val dir = dest.parentFile ?: filesDir
            val partial = java.io.File(dest.path + ".part").length()
            if (dir.usableSpace + partial < r.bytes + (512L shl 20)) throw IOException(
                "저장 공간이 부족합니다. ISO(${r.sizeText})와 Windows 설치(15GB 이상)를 위한 공간을 비워 주세요."
            )
            Vm.phase = Vm.Phase.DOWNLOADING
            Vm.cancel = false
            Vm.detail = "${r.name} 다운로드 연결 중..."
            updateNote("${r.name} 다운로드 연결 중...", -1f)
            Downloader(
                url = r.url, dest = dest, connections = 8,
                onProgress = { done, total, bps ->
                    val f = done.toFloat() / total
                    val left = if (bps > 1) ((total - done) / bps).toLong() else -1L
                    Vm.progress = f
                    Vm.detail = "%.2f / %.2f GB · %.1f MB/s%s".format(
                        done / 1e9, total / 1e9, bps / 1e6,
                        if (left >= 0) " · 남은 시간 ${formatTime(left)}" else ""
                    )
                    updateNote("${r.name} 받는 중 ${(f * 100).toInt()}%", f)
                },
                isCancelled = { Vm.cancel },
            ).run()
            iso = dest
        }

        Vm.phase = Vm.Phase.PREPARING
        Vm.detail = "QEMU 펌웨어 준비 중..."
        updateNote("설치 준비 중...", -1f)
        QemuManager.extractFirmware(this) { Vm.progress = it }
        Vm.progress = -1f
        Vm.detail = "가상 디스크 준비 중..."
        QemuManager.ensureDisk(this)
        Prefs.get(this).edit().putBoolean(Prefs.INSTALL_STARTED, true).apply()
        val args = QemuManager.buildArgs(this, Vm.Mode.INSTALL, iso, DriverProfile.QUALCOMM_DEFAULT)
        launch(args, Vm.Mode.INSTALL)
    }

    // ---------- 부팅 ----------
    private fun doBoot() {
        val args = QemuManager.readBootConfig(this)
            ?: throw IOException("부팅 설정이 없습니다. 설치 파일 쓰기를 먼저 눌러 주세요.")
        launch(args, Vm.Mode.BOOT)
    }

    private fun launch(args: List<String>, mode: Vm.Mode) {
        Vm.phase = Vm.Phase.STARTING
        Vm.mode = mode
        Vm.progress = -1f
        Vm.detail = "QEMU 시작 중..."
        updateNote("Tiny11 시작 중...", -1f)

        val started = System.currentTimeMillis()
        val p = QemuManager.start(this, args)
        Vm.process = p
        acquireWakeLock()

        while (p.isAlive && System.currentTimeMillis() - started < 60_000) {
            if (QemuManager.vncReady()) break
            Thread.sleep(500)
        }
        if (p.isAlive) {
            Vm.phase = Vm.Phase.RUNNING
            Vm.detail = if (mode == Vm.Mode.INSTALL) "Windows 설치 화면 실행 중" else "Tiny11 실행 중"
            updateNote(Vm.detail, null, force = true)
        }

        val code = p.waitFor()
        Vm.process = null
        val ranFor = System.currentTimeMillis() - started
        if (code != 0 || ranFor < 15_000) {
            Vm.lastError = "QEMU 가 종료되었습니다 (코드 $code).\n" + QemuManager.logTail(this)
        }
    }

    private fun finish() {
        Vm.phase = Vm.Phase.IDLE
        Vm.mode = null
        Vm.progress = -1f
        Vm.detail = ""
        Vm.process = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tiny11:vm").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    // ---------- 알림 ----------
    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Tiny11 가상 머신", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun note(text: String, progress: Float?): Notification {
        val target = if (Vm.phase == Vm.Phase.RUNNING) ViewerActivity::class.java else MainActivity::class.java
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, target).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Tiny11")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pi)
        if (progress != null) {
            if (progress < 0) b.setProgress(0, 0, true) else b.setProgress(1000, (progress * 1000).toInt(), false)
        }
        return b.build()
    }

    private fun startFg(n: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTE_ID, n)
        }
    }

    private fun updateNote(text: String, progress: Float?, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNote < 1000) return
        lastNote = now
        getSystemService(NotificationManager::class.java).notify(NOTE_ID, note(text, progress))
    }

    private fun formatTime(sec: Long): String = when {
        sec >= 3600 -> "${sec / 3600}시간 ${sec % 3600 / 60}분"
        sec >= 60 -> "${sec / 60}분"
        else -> "${sec}초"
    }
}
