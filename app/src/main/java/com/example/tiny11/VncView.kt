package com.example.tiny11

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * VM 화면을 그리고 터치/키보드를 VNC 로 보낸다.
 *  - 탭: 왼쪽 클릭
 *  - 길게 누르기: 오른쪽 클릭
 *  - 한 손가락 끌기: 왼쪽 버튼 누른 채 끌기
 *  - 두 손가락 위아래: 스크롤
 */
@SuppressLint("ViewConstructor")
class VncView(ctx: Context, private val client: VncClient) : View(ctx) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val handlerMain = Handler(Looper.getMainLooper())
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()

    private var scale = 1f
    private var offX = 0f
    private var offY = 0f

    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var longPressed = false
    private var scrolling = false
    private var scrollAcc = 0f
    private var lastScrollY = 0f
    private var fx = 0
    private var fy = 0

    private val longPress = Runnable {
        longPressed = true
        performHapticFeedback(LONG_CLICK_HAPTIC)
        client.pointer(fx, fy, 4)
        client.pointer(fx, fy, 0)
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        setBackgroundColor(Color.BLACK)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        synchronized(client.lock) {
            val b = client.bitmap ?: return
            scale = min(width / b.width.toFloat(), height / b.height.toFloat())
            offX = (width - b.width * scale) / 2f
            offY = (height - b.height * scale) / 2f
            canvas.save()
            canvas.translate(offX, offY)
            canvas.scale(scale, scale)
            canvas.drawBitmap(b, 0f, 0f, paint)
            canvas.restore()
        }
    }

    private fun toFb(x: Float, y: Float) {
        val w = client.fbWidth
        val h = client.fbHeight
        if (w <= 0 || h <= 0 || scale <= 0f) return
        fx = ((x - offX) / scale).toInt().coerceIn(0, w - 1)
        fy = ((y - offY) / scale).toInt().coerceIn(0, h - 1)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y
                dragging = false; longPressed = false; scrolling = false
                toFb(e.x, e.y)
                client.pointer(fx, fy, 0)
                handlerMain.postDelayed(longPress, LONG_PRESS_MS)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                handlerMain.removeCallbacks(longPress)
                if (dragging) { client.pointer(fx, fy, 0); dragging = false }
                scrolling = true
                scrollAcc = 0f
                lastScrollY = avgY(e)
            }
            MotionEvent.ACTION_MOVE -> {
                if (scrolling && e.pointerCount >= 2) {
                    val y = avgY(e)
                    scrollAcc += y - lastScrollY
                    lastScrollY = y
                    while (abs(scrollAcc) >= SCROLL_STEP) {
                        val up = scrollAcc > 0   // 손가락을 아래로 = 화면 위로
                        client.pointer(fx, fy, if (up) 8 else 16)
                        client.pointer(fx, fy, 0)
                        scrollAcc += if (up) -SCROLL_STEP else SCROLL_STEP
                    }
                } else if (!scrolling && !longPressed) {
                    if (!dragging && hypot(e.x - downX, e.y - downY) > slop) {
                        handlerMain.removeCallbacks(longPress)
                        dragging = true
                        client.pointer(fx, fy, 1)
                    }
                    if (dragging) {
                        toFb(e.x, e.y)
                        client.pointer(fx, fy, 1)
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                handlerMain.removeCallbacks(longPress)
                when {
                    dragging -> { toFb(e.x, e.y); client.pointer(fx, fy, 0) }
                    !longPressed && !scrolling -> { client.pointer(fx, fy, 1); client.pointer(fx, fy, 0) }
                }
                dragging = false
            }
            MotionEvent.ACTION_CANCEL -> {
                handlerMain.removeCallbacks(longPress)
                if (dragging) client.pointer(fx, fy, 0)
                dragging = false
            }
        }
        return true
    }

    private fun avgY(e: MotionEvent): Float {
        var s = 0f
        for (i in 0 until e.pointerCount) s += e.getY(i)
        return s / e.pointerCount
    }

    // ---------- 키보드 ----------
    fun showKeyboard() {
        requestFocus()
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        // 영문 키보드 (조합 없이 바로 입력). Windows 쪽 자판은 영어(미국)로 가정.
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_ACTION_NONE
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                if (text != null) sendText(text.toString())
                return true
            }
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                repeat(maxOf(beforeLength, 1)) { client.keyTap(XK_BACKSPACE) }
                return true
            }
            override fun sendKeyEvent(event: KeyEvent?): Boolean {
                if (event != null && event.action == KeyEvent.ACTION_DOWN) handleKey(event)
                return true
            }
            override fun performEditorAction(actionCode: Int): Boolean {
                client.keyTap(XK_RETURN); return true
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        handleKey(event) || super.onKeyDown(keyCode, event)

    private fun handleKey(e: KeyEvent): Boolean {
        val sym = when (e.keyCode) {
            KeyEvent.KEYCODE_DEL -> XK_BACKSPACE
            KeyEvent.KEYCODE_FORWARD_DEL -> 0xffff
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> XK_RETURN
            KeyEvent.KEYCODE_TAB -> 0xff09
            KeyEvent.KEYCODE_ESCAPE -> 0xff1b
            KeyEvent.KEYCODE_DPAD_LEFT -> 0xff51
            KeyEvent.KEYCODE_DPAD_UP -> 0xff52
            KeyEvent.KEYCODE_DPAD_RIGHT -> 0xff53
            KeyEvent.KEYCODE_DPAD_DOWN -> 0xff54
            KeyEvent.KEYCODE_MOVE_HOME -> 0xff50
            KeyEvent.KEYCODE_MOVE_END -> 0xff57
            KeyEvent.KEYCODE_PAGE_UP -> 0xff55
            KeyEvent.KEYCODE_PAGE_DOWN -> 0xff56
            KeyEvent.KEYCODE_SPACE -> 0x20
            else -> {
                val u = e.unicodeChar
                if (u > 0) charKeysym(u) else return false
            }
        }
        client.keyTap(sym)
        return true
    }

    private fun sendText(s: String) {
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            client.keyTap(charKeysym(cp))
            i += Character.charCount(cp)
        }
    }

    private fun charKeysym(cp: Int): Int = when {
        cp == '\n'.code -> XK_RETURN
        cp in 0x20..0x7e || cp in 0xa0..0xff -> cp
        else -> 0x01000000 or cp
    }

    companion object {
        const val XK_BACKSPACE = 0xff08
        const val XK_RETURN = 0xff0d
        private const val LONG_PRESS_MS = 450L
        private const val SCROLL_STEP = 40f
        private const val LONG_CLICK_HAPTIC = android.view.HapticFeedbackConstants.LONG_PRESS
    }
}
