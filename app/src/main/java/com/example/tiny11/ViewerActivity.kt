package com.example.tiny11

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** VM 화면 보기. 가로 전체 화면으로 VNC 화면을 보여 준다. */
class ViewerActivity : Activity(), VncClient.Listener {
    private lateinit var client: VncClient
    private lateinit var view: VncView
    private lateinit var status: TextView
    private lateinit var bar: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        client = VncClient("127.0.0.1", QemuManager.VNC_PORT, this)
        view = VncView(this, client)

        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            text = "VM 화면에 연결하는 중..."
        }

        bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0x88000000.toInt())
            addView(small("키보드") { view.showKeyboard() })
            addView(small("Win") { client.keyTap(0xffeb) })
            addView(small("Esc") { client.keyTap(0xff1b) })
            addView(small("Ctrl+Alt+Del") { client.keyTap(0xffe3, 0xffe9, 0xffff) })
            addView(small("숨기기") { toggleBar() })
            addView(small("닫기") { finish() })
        }

        val root = FrameLayout(this)
        root.addView(view, FrameLayout.LayoutParams(-1, -1))
        root.addView(status, FrameLayout.LayoutParams(-1, -1))
        root.addView(bar, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        // 막대를 숨겼을 때 다시 꺼내는 작은 버튼
        root.addView(small("☰") { toggleBar() }.apply { alpha = 0.6f; tag = "menu"; visibility = View.GONE },
            FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        setContentView(root)
        hideSystemBars()

        client.start()
    }

    private fun toggleBar() {
        val menu = window.decorView.findViewWithTag<View>("menu")
        if (bar.visibility == View.VISIBLE) {
            bar.visibility = View.GONE; menu.visibility = View.VISIBLE
        } else {
            bar.visibility = View.VISIBLE; menu.visibility = View.GONE
        }
    }

    private fun small(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        minWidth = 0; minimumWidth = 0
        minHeight = 0; minimumHeight = 0
        val p = (8 * resources.displayMetrics.density).toInt()
        setPadding(p * 2, p, p * 2, p)
        isFocusable = false
        setOnClickListener { onClick() }
    }

    private fun hideSystemBars() {
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onDestroy() {
        client.close()
        super.onDestroy()
    }

    // ---------- VncClient.Listener (네트워크 스레드에서 불림) ----------
    override fun onStatus(text: String) = runOnUiThread {
        val extra = if (!Vm.vmOn) "\n\nVM 이 꺼져 있습니다. 앱에서 설치하기나 부팅 시작을 누르세요." else ""
        status.text = text + extra
        status.visibility = View.VISIBLE
    }

    override fun onConnected() = runOnUiThread {
        status.visibility = View.GONE
        view.requestFocus()
    }

    override fun onFrame() {
        view.postInvalidate()
    }

    override fun onClosed(reason: String) = runOnUiThread {
        status.text = if (!Vm.vmOn) "VM 이 꺼졌습니다." else "연결이 끊겼습니다: $reason"
        status.visibility = View.VISIBLE
    }
}
