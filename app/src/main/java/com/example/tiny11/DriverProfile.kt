package com.example.tiny11

import android.app.ActivityManager
import android.content.Context

/**
 * "드라이버 선택" 항목.
 * 실제 Windows 드라이버가 아니라 QEMU 실행 옵션 프리셋이다 (코어 수, RAM, TCG 멀티스레드).
 * notes 는 화면에 보이는 설명 줄이며 동작에는 영향이 없다.
 */
enum class DriverProfile(val label: String, vararg val notes: String) {
    QUALCOMM_DEFAULT(
        "Qualcomm 기본 드라이버",
        "Mesa Turnip A8xx (Adreno 8**, S26, 실험)",
        "Mesa Turnip 26.0.0 (Adreno 6**/7**, 탭 S8)",
    );

    /** 가상 CPU 코어 수: 폰 코어의 절반, 2~4개 */
    fun cores(): Int = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

    /** 가상 RAM(MB): 폰 RAM 의 1/3, 2~4GB, 256MB 단위 */
    fun ramMb(ctx: Context): Int {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val mb = (mi.totalMem / (1024 * 1024) / 3).toInt()
        return (mb / 256 * 256).coerceIn(2048, 4096)
    }

    fun summary(ctx: Context): String =
        "가상 CPU ${cores()}코어 · RAM ${ramMb(ctx) / 1024.0}GB · TCG 멀티스레드".replace(".0GB", "GB")
}
