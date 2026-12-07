package com.example.tiny11

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var scroll: ScrollView
    private lateinit var tvStatus: TextView
    private lateinit var tvRelease: TextView
    private lateinit var tvIso: TextView
    private lateinit var bVersion: Button
    private lateinit var bInstall: Button
    private lateinit var progress: ProgressBar
    private lateinit var tvProgress: TextView
    private lateinit var bCancel: Button
    private lateinit var bMarkDone: Button
    private lateinit var bBoot: Button
    private lateinit var bView: Button
    private lateinit var bPower: Button
    private lateinit var bKill: Button
    private lateinit var tvError: TextView
    private lateinit var bootSection: LinearLayout
    private lateinit var tvDriver: TextView
    private lateinit var bWrite: Button
    private lateinit var writeBar: ProgressBar
    private lateinit var tvWrite: TextView
    private lateinit var bBootStart: Button
    private var overlay: View? = null

    private var writing = false
    private var writeDone = false
    private var lastPhase = Vm.phase

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() { refresh(); handler.postDelayed(this, 500) }
    }

    private val prefs get() = Prefs.get(this)
    private var installed: Boolean
        get() = prefs.getBoolean(Prefs.INSTALLED, false)
        set(v) { prefs.edit().putBoolean(Prefs.INSTALLED, v).apply() }

    // ================= 화면 구성 =================
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }
        col.addView(text("Tiny11 런처", 26f, bold = true))
        tvStatus = text("", 15f).also { col.addView(it, margins(top = 6)) }

        // --- Windows 버전 ---
        col.addView(header("Windows 버전"))
        val card = card()
        tvRelease = text("", 15f).also { card.addView(it) }
        tvIso = text("", 13f, color = 0xFF666666.toInt()).also { card.addView(it, margins(top = 6)) }
        bVersion = btn("버전 선택") {
            Win11Release.showPicker(this) { r -> toast("${r.name} 선택됨"); refresh() }
        }
        card.addView(bVersion, margins(top = 8))
        col.addView(card)

        // --- 설치 ---
        col.addView(header("1. 설치"))
        bInstall = btn("Tiny11 설치하기") { onInstall() }.also { col.addView(it) }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        col.addView(progress, margins(top = 8))
        tvProgress = text("", 13f).also { col.addView(it) }
        bCancel = btn("다운로드 멈추기") { Vm.cancel = true }.also { col.addView(it) }
        bMarkDone = btn("Windows 설치 완료 표시") { onMarkDone() }.also { col.addView(it, margins(top = 8)) }

        // --- 부팅 ---
        col.addView(header("2. 부팅"))
        bBoot = btn("Tiny11 부팅") { showDriverOverlay() }.also { col.addView(it) }

        // --- 실행 중 ---
        bView = btn("실행 중인 화면 보기") { openViewer() }.also { col.addView(it, margins(top = 12)) }
        bPower = btn("VM 종료 (전원 버튼)") {
            thread { QemuManager.powerdown() }
            toast("Windows 에 종료 신호를 보냈습니다. 꺼지는 데 시간이 걸릴 수 있습니다.")
        }.also { col.addView(it) }
        bKill = btn("VM 강제 종료") { confirmKill() }.also { col.addView(it) }
        tvError = text("", 13f, color = 0xFFC62828.toInt()).also {
            it.setTextIsSelectable(true); col.addView(it, margins(top = 12))
        }

        // --- 부팅 준비 (드라이버 확인 뒤 아래쪽에 나타남) ---
        col.addView(View(this), LinearLayout.LayoutParams(-1, dp(240)))
        bootSection = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        bootSection.addView(header("부팅 준비"))
        tvDriver = text("", 14f).also { bootSection.addView(it) }
        bWrite = btn("설치 파일 쓰기") { onWrite() }.also { bootSection.addView(it, margins(top = 8)) }
        writeBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000; visibility = View.GONE
        }
        bootSection.addView(writeBar, margins(top = 6))
        tvWrite = text("", 13f).also { bootSection.addView(it) }
        bBootStart = btn("부팅 시작") { onBootStart() }.also { bootSection.addView(it, margins(top = 8)) }
        col.addView(bootSection)

        col.addView(View(this), LinearLayout.LayoutParams(-1, dp(40)))
        col.addView(btn("처음부터 다시") { onReset() })

        scroll = ScrollView(this).apply { addView(col) }
        root = FrameLayout(this).apply { addView(scroll) }
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        handler.post(ticker)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (overlay != null) closeOverlay() else super.onBackPressed()
    }

    // ================= 상태 표시 =================
    private fun refresh() {
        val r = Win11Release.selected(this)
        val iso = QemuManager.isoFor(this, r)
        tvRelease.text = "${r.name} · ${r.sizeText}\n${r.note}"
        val part = File(QemuManager.downloadTarget(this, r).path + ".part")
        tvIso.text = when {
            iso.exists() -> "ISO 준비됨: ${iso.absolutePath}"
            part.exists() -> "ISO 일부만 받음. 설치하기를 누르면 이어서 받습니다."
            else -> "ISO 없음. 설치하기를 누르면 받거나 Download 폴더에서 고를 수 있습니다."
        }

        val phase = Vm.phase
        val busy = Vm.busy
        tvStatus.text = when (phase) {
            Vm.Phase.IDLE -> when {
                !QemuManager.hasQemu(this) -> "QEMU 실행 파일이 없습니다. PC 에서 get_qemu.py 를 실행한 뒤 다시 빌드하세요."
                installed -> "설치 완료. Tiny11 부팅을 누르세요."
                else -> "Tiny11 설치하기를 눌러 시작하세요."
            }
            Vm.Phase.DOWNLOADING -> "ISO 받는 중"
            Vm.Phase.PREPARING -> "준비 중"
            Vm.Phase.STARTING -> "VM 시작 중"
            Vm.Phase.RUNNING -> if (Vm.mode == Vm.Mode.INSTALL) "Windows 설치 실행 중" else "Tiny11 실행 중"
        }

        bVersion.isEnabled = !busy
        bInstall.isEnabled = !busy
        val showBar = phase == Vm.Phase.DOWNLOADING || phase == Vm.Phase.PREPARING || phase == Vm.Phase.STARTING
        progress.visibility = if (showBar) View.VISIBLE else View.GONE
        progress.isIndeterminate = Vm.progress < 0
        if (Vm.progress >= 0) progress.progress = (Vm.progress * 1000).toInt()
        tvProgress.text = if (busy) Vm.detail else ""
        tvProgress.visibility = if (busy && Vm.detail.isNotEmpty()) View.VISIBLE else View.GONE
        bCancel.visibility = if (phase == Vm.Phase.DOWNLOADING) View.VISIBLE else View.GONE

        bMarkDone.text = if (installed) "✓ Windows 설치 완료됨" else "Windows 설치 완료 표시"
        bMarkDone.isEnabled = !installed && prefs.getBoolean(Prefs.INSTALL_STARTED, false)
        bBoot.isEnabled = installed && !busy && overlay == null

        val on = Vm.vmOn
        bView.visibility = if (on) View.VISIBLE else View.GONE
        bPower.visibility = if (phase == Vm.Phase.RUNNING) View.VISIBLE else View.GONE
        bKill.visibility = if (on) View.VISIBLE else View.GONE

        val err = Vm.lastError
        tvError.text = err ?: ""
        tvError.visibility = if (err.isNullOrEmpty()) View.GONE else View.VISIBLE

        bWrite.isEnabled = !writing && !writeDone && !busy
        bBootStart.isEnabled = writeDone && !busy

        // VM 화면이 준비되면 자동으로 화면 열기
        if (phase == Vm.Phase.RUNNING && lastPhase != Vm.Phase.RUNNING) openViewer()
        lastPhase = phase
    }

    // ================= 1. 설치 =================
    private fun onInstall() {
        if (!QemuManager.hasQemu(this) || !QemuManager.hasFirmwareAssets(this)) {
            alert(
                "QEMU 파일이 없습니다",
                "앱 안에 QEMU 실행 파일이나 펌웨어가 없습니다.\n\n" +
                    "PC 의 프로젝트 폴더에서 python get_qemu.py 를 실행한 뒤 Android Studio 에서 다시 Run 하세요."
            )
            return
        }
        val r = Win11Release.selected(this)
        if (QemuManager.isoFor(this, r).exists()) { startInstall(); return }
        AlertDialog.Builder(this)
            .setTitle("${r.name} ISO 가져오기")
            .setMessage(
                "ISO(${r.sizeText})를 어떻게 가져올까요?\n\n" +
                    "• 인터넷에서 받기: 연결 8개로 나눠 받습니다. 끊기면 이어서 받습니다.\n" +
                    "• Download 폴더에서 찾기: PC 에서 미리 받아 폰의 Download 폴더에 넣어 둔 ISO 를 씁니다. 가장 빠릅니다."
            )
            .setPositiveButton("인터넷에서 받기") { _, _ -> startInstall() }
            .setNeutralButton("Download 폴더에서 찾기") { _, _ -> pickFromDownloads(r) }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun startInstall() {
        Vm.lastError = null
        VmService.send(this, VmService.ACTION_INSTALL)
        refresh()
    }

    private fun pickFromDownloads(r: Win11Release) {
        if (!Environment.isExternalStorageManager()) {
            AlertDialog.Builder(this)
                .setTitle("파일 접근 권한 필요")
                .setMessage("Download 폴더의 ISO 를 읽으려면 \"모든 파일 접근\" 권한이 필요합니다.\n다음 화면에서 Tiny11 을 허용한 뒤 돌아와서 설치하기를 다시 누르세요.")
                .setPositiveButton("설정 열기") { _, _ ->
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
                    )
                }
                .setNegativeButton("취소", null)
                .show()
            return
        }
        @Suppress("DEPRECATION")
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val isos = (dir.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(".iso", true) && it.length() > (500L shl 20) }
            .sortedByDescending { it.name.equals(r.originalName, true) }
        if (isos.isEmpty()) {
            alert("ISO 없음", "Download 폴더(${dir.absolutePath})에 500MB 넘는 .iso 파일이 없습니다.\nPC 에서 받은 ISO 를 USB 로 Download 폴더에 복사하세요.")
            return
        }
        val labels = isos.map { "${it.name}\n%.2f GB".format(it.length() / 1e9) }.toTypedArray<CharSequence>()
        AlertDialog.Builder(this)
            .setTitle("${r.name} 로 쓸 ISO 선택")
            .setItems(labels) { _, which ->
                prefs.edit().putString(Prefs.ISO_PATH + r.id, isos[which].absolutePath).apply()
                toast("${isos[which].name} 를 씁니다")
                startInstall()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun onMarkDone() {
        AlertDialog.Builder(this)
            .setTitle("Windows 설치가 끝났나요?")
            .setMessage(
                "Windows 바탕화면이 나온 뒤에 누르세요.\n" +
                    "설치 중인 VM 이 켜져 있으면 종료합니다. 이후에는 Tiny11 부팅으로 켭니다."
            )
            .setPositiveButton("완료") { _, _ ->
                installed = true
                if (Vm.vmOn) thread { QemuManager.powerdown() }
                offerDeleteIso()
                refresh()
            }
            .setNegativeButton("아직", null)
            .show()
    }

    private fun offerDeleteIso() {
        val r = Win11Release.selected(this)
        val iso = QemuManager.downloadTarget(this, r)
        if (!iso.exists()) return
        AlertDialog.Builder(this)
            .setTitle("ISO 파일 지우기")
            .setMessage("설치가 끝나서 ISO(${r.sizeText})는 더 필요 없습니다. 지워서 공간을 확보할까요?")
            .setPositiveButton("지우기") { _, _ ->
                thread {
                    // 설치 VM 이 꺼질 때까지 잠깐 기다린 뒤 지운다
                    repeat(60) { if (Vm.vmOn) Thread.sleep(1000) }
                    iso.delete()
                }
            }
            .setNegativeButton("남겨 두기", null)
            .show()
    }

    // ================= 2. 부팅: 드라이버 창 =================
    private fun showDriverOverlay() {
        if (overlay != null) return
        val profile = DriverProfile.QUALCOMM_DEFAULT

        val dim = FrameLayout(this).apply {
            setBackgroundColor(0x99000000.toInt())
            isClickable = true   // 뒤 화면 터치 막기
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(16))
            background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(16).toFloat() }
            elevation = dp(8).toFloat()
        }
        box.addView(text("Tiny11 부팅", 20f, bold = true))
        box.addView(text("부팅에 쓸 드라이버를 선택하세요.", 14f), margins(top = 6))

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val bOk = btn("확인") {
            closeOverlay()
            tvDriver.text = "드라이버: ${profile.label}\n${profile.summary(this)}"
            writeDone = false
            tvWrite.text = ""
            bootSection.visibility = View.VISIBLE
            toast("아래로 내려서 설치 파일 쓰기를 누르세요")
            refresh()
        }.apply { isEnabled = false }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rowBg(false)
            addView(text(profile.label, 16f, bold = true))
            profile.notes.forEach { addView(text(it, 13f, color = 0xFF555555.toInt())) }
            addView(text(profile.summary(this@MainActivity), 12f, color = 0xFF1565C0.toInt()), margins(top = 4))
            setOnClickListener {
                background = rowBg(true)
                bOk.isEnabled = true
            }
        }
        list.addView(row)

        box.addView(btn("드라이버 선택하기") { list.visibility = View.VISIBLE }, margins(top = 12))
        box.addView(list, margins(top = 8))
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        buttons.addView(btn("취소") { closeOverlay() })
        buttons.addView(bOk, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        box.addView(buttons, margins(top = 12))

        dim.addView(box, FrameLayout.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.9).toInt(), -2, Gravity.CENTER
        ))
        root.addView(dim, FrameLayout.LayoutParams(-1, -1))
        overlay = dim
        refresh()
    }

    private fun closeOverlay() {
        overlay?.let { root.removeView(it) }
        overlay = null
    }

    private fun rowBg(selected: Boolean) = GradientDrawable().apply {
        cornerRadius = dp(10).toFloat()
        setColor(if (selected) 0xFFE3F2FD.toInt() else 0xFFF5F5F5.toInt())
        setStroke(dp(2), if (selected) 0xFF1565C0.toInt() else 0xFFDDDDDD.toInt())
    }

    // ================= 설치 파일 쓰기 / 부팅 시작 =================
    private fun onWrite() {
        writing = true
        writeBar.visibility = View.VISIBLE
        writeBar.isIndeterminate = false
        writeBar.progress = 0
        tvWrite.text = "펌웨어 쓰는 중..."
        refresh()
        thread {
            try {
                QemuManager.extractFirmware(this) { f ->
                    runOnUiThread { writeBar.progress = (f * 900).toInt() }
                }
                runOnUiThread { tvWrite.text = "가상 디스크 확인 중..." }
                QemuManager.ensureDisk(this)
                QemuManager.writeBootConfig(this, DriverProfile.QUALCOMM_DEFAULT)
                runOnUiThread {
                    writeBar.progress = 1000
                    tvWrite.text = "완료. 부팅 시작을 누르세요."
                    writeDone = true
                }
            } catch (e: Exception) {
                runOnUiThread { tvWrite.text = "실패: ${e.message}" }
            } finally {
                runOnUiThread { writing = false; refresh() }
            }
        }
    }

    private fun onBootStart() {
        if (!QemuManager.diskFile(this).exists()) {
            alert("디스크 없음", "가상 디스크가 없습니다. 먼저 Tiny11 설치하기로 Windows 를 설치하세요.")
            return
        }
        Vm.lastError = null
        VmService.send(this, VmService.ACTION_BOOT)
        writeDone = false
        bootSection.visibility = View.GONE
        writeBar.visibility = View.GONE
        scroll.smoothScrollTo(0, 0)
        toast("Tiny11 을 켜는 중입니다. 화면이 준비되면 자동으로 열립니다.")
        refresh()
    }

    // ================= 기타 =================
    private fun openViewer() {
        startActivity(Intent(this, ViewerActivity::class.java))
    }

    private fun confirmKill() {
        AlertDialog.Builder(this)
            .setTitle("VM 강제 종료")
            .setMessage("전원을 뽑는 것과 같습니다. Windows 설치나 저장 중인 작업이 망가질 수 있습니다.")
            .setPositiveButton("강제 종료") { _, _ -> thread { QemuManager.kill() } }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun onReset() {
        val items = arrayOf<CharSequence>(
            "진행 상태만 초기화 (설치된 Windows 유지)",
            "가상 디스크와 ISO 까지 모두 삭제",
        )
        AlertDialog.Builder(this)
            .setTitle("처음부터 다시")
            .setItems(items) { _, which ->
                val wipe = which == 1
                thread {
                    if (Vm.vmOn) QemuManager.kill()
                    Vm.cancel = true
                    repeat(20) { if (Vm.busy) Thread.sleep(500) }
                    val release = prefs.getString(Prefs.RELEASE, null)
                    prefs.edit().clear().putString(Prefs.RELEASE, release).apply()
                    if (wipe) {
                        QemuManager.diskFile(this).delete()
                        QemuManager.isoDir(this).listFiles()?.forEach {
                            if (it.name.startsWith("tiny11-")) it.delete()
                        }
                    } else if (QemuManager.diskFile(this).exists()) {
                        // 디스크를 유지하면 설치는 이미 시작된 것으로 둔다
                        prefs.edit().putBoolean(Prefs.INSTALL_STARTED, true).apply()
                    }
                    Vm.lastError = null
                    runOnUiThread {
                        closeOverlay()
                        writeDone = false
                        bootSection.visibility = View.GONE
                        toast(if (wipe) "모두 삭제했습니다" else "초기화했습니다")
                        refresh()
                    }
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    // ================= 작은 도우미 =================
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun margins(top: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(top) }

    private fun text(s: String, sp: Float, bold: Boolean = false, color: Int = 0xFF222222.toInt()) =
        TextView(this).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun header(s: String) = text(s, 18f, bold = true).apply {
        setPadding(0, dp(22), 0, dp(8))
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(0xFFF3F3F3.toInt())
        }
    }

    private fun btn(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun alert(title: String, msg: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton("확인", null).show()
    }
}
