package com.example.tiny11

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.math.min

/**
 * 여러 연결로 나눠 받는 다운로더.
 * archive.org 처럼 연결 하나당 속도를 제한하는 서버에서 훨씬 빠르다.
 * 끊겨도 .meta 파일에 진행 상황을 남겨 두어 다음에 이어서 받는다.
 */
class Downloader(
    private val url: String,
    private val dest: File,
    private val connections: Int = 8,
    private val onProgress: (done: Long, total: Long, bytesPerSec: Double) -> Unit,
    private val isCancelled: () -> Boolean,
) {
    class Cancelled : IOException("다운로드를 멈췄습니다. 설치하기를 다시 누르면 이어서 받습니다.")

    private fun open(range: String?): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 30_000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "Tiny11Launcher/3.0")
        c.setRequestProperty("Accept-Encoding", "identity")
        if (range != null) c.setRequestProperty("Range", "bytes=$range")
        return c
    }

    /** (전체 크기, 나눠 받기 가능 여부) */
    private fun probe(): Pair<Long, Boolean> {
        val c = open("0-0")
        try {
            return when (val code = c.responseCode) {
                206 -> {
                    val cr = c.getHeaderField("Content-Range")
                        ?: throw IOException("서버가 파일 크기를 알려 주지 않습니다")
                    cr.substringAfter('/').trim().toLong() to true
                }
                200 -> c.contentLengthLong to false
                else -> throw IOException("서버 응답 오류 ($code)")
            }
        } finally {
            c.disconnect()
        }
    }

    fun run() {
        dest.parentFile?.mkdirs()
        val (total, ranged) = probe()
        if (total <= 0) throw IOException("파일 크기를 알 수 없습니다")

        val part = File(dest.path + ".part")
        val meta = File(dest.path + ".meta")
        val n = if (ranged) connections else 1

        // 구간 나누기 (이전 진행 상황이 있으면 불러오기)
        var starts = LongArray(0)
        var ends = LongArray(0)
        var done = AtomicLongArray(0)
        val loaded = ranged && part.isFile && part.length() == total && meta.isFile && runCatching {
            val lines = meta.readLines()
            if (lines[0].toLong() != total) error("size")
            val segs = lines.drop(1).filter { it.isNotBlank() }.map { l -> l.split(" ").map(String::toLong) }
            starts = LongArray(segs.size) { segs[it][0] }
            ends = LongArray(segs.size) { segs[it][1] }
            done = AtomicLongArray(LongArray(segs.size) { segs[it][2] })
        }.isSuccess
        if (!loaded) {
            part.delete(); meta.delete()
            val size = total / n
            starts = LongArray(n) { it * size }
            ends = LongArray(n) { if (it == n - 1) total - 1 else (it + 1) * size - 1 }
            done = AtomicLongArray(n)
            RandomAccessFile(part, "rw").use { it.setLength(total) }
        }

        fun saveMeta() {
            if (!ranged) return
            val sb = StringBuilder().append(total).append('\n')
            for (i in starts.indices) sb.append("${starts[i]} ${ends[i]} ${done.get(i)}\n")
            meta.writeText(sb.toString())
        }
        saveMeta()

        val raf = RandomAccessFile(part, "rw")
        val ch = raf.channel
        val stop = AtomicBoolean(false)
        val error = AtomicReference<IOException?>(null)

        val workers = starts.indices.map { i ->
            thread(name = "dl-$i") { worker(i, starts, ends, done, ranged, ch, stop, error) }
        }

        fun sum(): Long { var s = 0L; for (i in 0 until done.length()) s += done.get(i); return s }

        var lastBytes = sum()
        var lastTime = System.nanoTime()
        var speed = 0.0
        var lastSave = System.currentTimeMillis()
        while (workers.any { it.isAlive }) {
            Thread.sleep(500)
            if (isCancelled()) stop.set(true)
            val now = System.nanoTime()
            val d = sum()
            val inst = (d - lastBytes) / ((now - lastTime) / 1e9)
            speed = if (speed == 0.0) inst else speed * 0.8 + inst * 0.2
            lastBytes = d; lastTime = now
            onProgress(d, total, speed)
            if (System.currentTimeMillis() - lastSave > 2000) {
                saveMeta(); lastSave = System.currentTimeMillis()
            }
        }
        workers.forEach { it.join() }
        saveMeta()
        ch.force(false)
        raf.close()

        error.get()?.let { throw it }
        if (stop.get()) throw Cancelled()
        if (sum() != total) throw IOException("다운로드가 끝나지 않았습니다. 다시 누르면 이어서 받습니다.")
        dest.delete()
        if (!part.renameTo(dest)) throw IOException("받은 파일의 이름을 바꾸지 못했습니다")
        meta.delete()
    }

    private fun worker(
        i: Int, starts: LongArray, ends: LongArray, done: AtomicLongArray, ranged: Boolean,
        ch: FileChannel, stop: AtomicBoolean, error: AtomicReference<IOException?>,
    ) {
        var attempt = 0
        val buf = ByteArray(1 shl 16)
        while (!stop.get()) {
            val end = ends[i]
            val pos = starts[i] + done.get(i)
            if (pos > end) return
            try {
                val c = open(if (ranged) "$pos-$end" else null)
                try {
                    val code = c.responseCode
                    if (ranged && code != 206) throw IOException("서버가 나눠 받기를 거부했습니다 ($code)")
                    if (!ranged && code != 200) throw IOException("서버 응답 오류 ($code)")
                    c.inputStream.use { ins ->
                        var p = pos
                        while (!stop.get() && p <= end) {
                            val r = ins.read(buf)
                            if (r < 0) break
                            val len = min(r.toLong(), end - p + 1).toInt()
                            var w = 0
                            while (w < len) w += ch.write(ByteBuffer.wrap(buf, w, len - w), p + w)
                            p += len
                            done.addAndGet(i, len.toLong())
                            attempt = 0
                        }
                    }
                } finally {
                    c.disconnect()
                }
            } catch (e: IOException) {
                if (stop.get()) return
                attempt++
                if (!ranged) done.set(i, 0)   // 이어받기가 안 되는 서버면 처음부터
                if (attempt > 30) {
                    error.compareAndSet(null, IOException("다운로드 연결이 계속 끊깁니다: ${e.message}", e))
                    stop.set(true)
                    return
                }
                Thread.sleep(min(15_000L, 1_000L * attempt))
            }
        }
    }
}
