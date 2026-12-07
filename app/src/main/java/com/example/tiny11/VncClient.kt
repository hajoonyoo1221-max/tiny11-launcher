package com.example.tiny11

import android.graphics.Bitmap
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * QEMU 의 VNC 화면에 붙는 작은 RFB 클라이언트 (보안 없음, Raw/CopyRect/화면 크기 변경 지원).
 * 화면은 bitmap 에 그려지고, 읽거나 쓸 때는 lock 으로 묶는다.
 */
class VncClient(
    private val host: String,
    private val port: Int,
    private val listener: Listener,
) {
    interface Listener {
        fun onStatus(text: String)
        fun onConnected()
        fun onFrame()
        fun onClosed(reason: String)
    }

    val lock = Any()
    @Volatile var bitmap: Bitmap? = null
        private set
    @Volatile var fbWidth = 0
        private set
    @Volatile var fbHeight = 0
        private set

    @Volatile private var closed = false
    @Volatile private var socket: Socket? = null
    @Volatile private var out: DataOutputStream? = null
    private val writeLock = Any()
    private val sender = Executors.newSingleThreadExecutor()
    private var rawBuf = ByteArray(0)
    private var pixBuf = IntArray(0)

    fun start() {
        thread(name = "vnc") { runLoop() }
    }

    fun close() {
        closed = true
        try { socket?.close() } catch (_: IOException) {}
        sender.shutdownNow()
    }

    private fun runLoop() {
        val deadline = System.currentTimeMillis() + 120_000
        var s: Socket? = null
        while (!closed) {
            try {
                val t = Socket()
                t.connect(InetSocketAddress(host, port), 2000)
                s = t
                break
            } catch (e: IOException) {
                if (System.currentTimeMillis() > deadline) {
                    listener.onClosed("VM 화면(VNC)에 연결하지 못했습니다. VM 이 켜져 있는지 확인하세요.")
                    return
                }
                listener.onStatus("VM 화면 기다리는 중...")
                try { Thread.sleep(1000) } catch (_: InterruptedException) { return }
            }
        }
        if (closed || s == null) return
        socket = s
        try {
            s.tcpNoDelay = true
            val inp = DataInputStream(BufferedInputStream(s.getInputStream(), 1 shl 16))
            out = DataOutputStream(BufferedOutputStream(s.getOutputStream(), 1 shl 14))
            handshake(inp)
            listener.onConnected()
            readLoop(inp)
        } catch (e: Exception) {
            if (!closed) listener.onClosed(e.message ?: e.toString())
        } finally {
            close()
        }
    }

    private fun handshake(inp: DataInputStream) {
        val o = out!!
        val ver = ByteArray(12)
        inp.readFully(ver)
        val minor = String(ver, Charsets.US_ASCII).substring(8, 11).toIntOrNull() ?: 3
        if (minor >= 7) {
            o.write("RFB 003.00${if (minor >= 8) 8 else 7}\n".toByteArray(Charsets.US_ASCII)); o.flush()
            val n = inp.readUnsignedByte()
            if (n == 0) throw IOException("VNC 연결 거부: " + readString(inp))
            val types = ByteArray(n)
            inp.readFully(types)
            if (!types.contains(1.toByte())) throw IOException("지원하지 않는 VNC 인증 방식입니다")
            o.writeByte(1); o.flush()
            if (minor >= 8 && inp.readInt() != 0) throw IOException("VNC 인증 실패: " + readString(inp))
        } else {
            o.write("RFB 003.003\n".toByteArray(Charsets.US_ASCII)); o.flush()
            if (inp.readInt() != 1) throw IOException("지원하지 않는 VNC 인증 방식입니다")
        }
        // ClientInit (공유 연결)
        o.writeByte(1); o.flush()
        // ServerInit
        val w = inp.readUnsignedShort()
        val h = inp.readUnsignedShort()
        inp.readFully(ByteArray(16))
        readString(inp)
        resize(w, h)

        synchronized(writeLock) {
            // SetPixelFormat: 32bpp, little endian, R<<16 G<<8 B -> ARGB int
            o.writeByte(0); o.write(ByteArray(3))
            o.writeByte(32); o.writeByte(24); o.writeByte(0); o.writeByte(1)
            o.writeShort(255); o.writeShort(255); o.writeShort(255)
            o.writeByte(16); o.writeByte(8); o.writeByte(0)
            o.write(ByteArray(3))
            // SetEncodings: CopyRect, Raw, DesktopSize
            val encs = intArrayOf(1, 0, -223)
            o.writeByte(2); o.writeByte(0); o.writeShort(encs.size)
            encs.forEach { o.writeInt(it) }
            o.flush()
        }
        requestUpdate(false)
    }

    private fun readString(inp: DataInputStream): String {
        val len = inp.readInt()
        val b = ByteArray(len)
        inp.readFully(b)
        return String(b, Charsets.UTF_8)
    }

    private fun readLoop(inp: DataInputStream) {
        while (!closed) {
            when (val type = inp.readUnsignedByte()) {
                0 -> { // FramebufferUpdate
                    inp.readUnsignedByte()
                    val n = inp.readUnsignedShort()
                    repeat(n) { readRect(inp) }
                    listener.onFrame()
                    requestUpdate(true)
                }
                1 -> { // SetColourMapEntries
                    inp.readUnsignedByte(); inp.readUnsignedShort()
                    val count = inp.readUnsignedShort()
                    inp.readFully(ByteArray(count * 6))
                }
                2 -> {} // Bell
                3 -> { // ServerCutText
                    inp.readFully(ByteArray(3))
                    inp.readFully(ByteArray(inp.readInt()))
                }
                else -> throw IOException("알 수 없는 VNC 메시지 ($type)")
            }
        }
    }

    private fun readRect(inp: DataInputStream) {
        val x = inp.readUnsignedShort()
        val y = inp.readUnsignedShort()
        val w = inp.readUnsignedShort()
        val h = inp.readUnsignedShort()
        when (val enc = inp.readInt()) {
            0 -> { // Raw
                val count = w * h
                if (count == 0) return
                if (rawBuf.size < count * 4) rawBuf = ByteArray(count * 4)
                if (pixBuf.size < count) pixBuf = IntArray(count)
                inp.readFully(rawBuf, 0, count * 4)
                ByteBuffer.wrap(rawBuf, 0, count * 4).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(pixBuf, 0, count)
                for (i in 0 until count) pixBuf[i] = pixBuf[i] or -0x1000000
                synchronized(lock) {
                    val b = bitmap ?: return
                    if (x + w <= b.width && y + h <= b.height) b.setPixels(pixBuf, 0, w, x, y, w, h)
                }
            }
            1 -> { // CopyRect
                val sx = inp.readUnsignedShort()
                val sy = inp.readUnsignedShort()
                if (w * h == 0) return
                synchronized(lock) {
                    val b = bitmap ?: return
                    if (sx + w <= b.width && sy + h <= b.height && x + w <= b.width && y + h <= b.height) {
                        val tmp = IntArray(w * h)
                        b.getPixels(tmp, 0, w, sx, sy, w, h)
                        b.setPixels(tmp, 0, w, x, y, w, h)
                    }
                }
            }
            -223 -> resize(w, h) // DesktopSize
            else -> throw IOException("지원하지 않는 VNC 인코딩 ($enc)")
        }
    }

    private fun resize(w: Int, h: Int) {
        synchronized(lock) {
            bitmap = Bitmap.createBitmap(maxOf(w, 1), maxOf(h, 1), Bitmap.Config.ARGB_8888)
            fbWidth = w
            fbHeight = h
        }
        listener.onFrame()
    }

    private fun requestUpdate(incremental: Boolean) {
        val o = out ?: return
        synchronized(writeLock) {
            o.writeByte(3); o.writeByte(if (incremental) 1 else 0)
            o.writeShort(0); o.writeShort(0); o.writeShort(fbWidth); o.writeShort(fbHeight)
            o.flush()
        }
    }

    // ---------- 입력 보내기 (아무 스레드에서나 불러도 됨) ----------
    private fun send(block: (DataOutputStream) -> Unit) {
        if (closed) return
        try {
            sender.execute {
                val o = out ?: return@execute
                try {
                    synchronized(writeLock) { block(o); o.flush() }
                } catch (_: IOException) {}
            }
        } catch (_: Exception) {}
    }

    /** mask: 1 왼쪽, 2 가운데, 4 오른쪽, 8 휠 위, 16 휠 아래 */
    fun pointer(x: Int, y: Int, mask: Int) = send { o ->
        o.writeByte(5); o.writeByte(mask); o.writeShort(x); o.writeShort(y)
    }

    fun key(keysym: Int, down: Boolean) = send { o ->
        o.writeByte(4); o.writeByte(if (down) 1 else 0); o.writeShort(0); o.writeInt(keysym)
    }

    /** 여러 키를 순서대로 누르고 거꾸로 뗀다 (예: Ctrl+Alt+Del) */
    fun keyTap(vararg keysyms: Int) {
        keysyms.forEach { key(it, true) }
        keysyms.reversed().forEach { key(it, false) }
    }
}
