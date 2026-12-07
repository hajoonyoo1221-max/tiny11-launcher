package com.example.tiny11

/** 앱 전체가 함께 보는 VM 상태. 서비스가 바꾸고 화면은 0.5초마다 읽는다. */
object Vm {
    enum class Phase { IDLE, DOWNLOADING, PREPARING, STARTING, RUNNING }
    enum class Mode { INSTALL, BOOT }

    @Volatile var phase: Phase = Phase.IDLE
    @Volatile var mode: Mode? = null
    /** 0~1, 모르면 -1 */
    @Volatile var progress: Float = -1f
    @Volatile var detail: String = ""
    @Volatile var lastError: String? = null
    @Volatile var cancel: Boolean = false
    @Volatile var process: Process? = null

    val busy: Boolean get() = phase != Phase.IDLE
    val vmOn: Boolean get() = phase == Phase.STARTING || phase == Phase.RUNNING
}
