package dev.miclink

import java.io.Closeable
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import kotlin.math.abs

internal interface Capture : Closeable {
    fun read(frame: ShortArray)
}

// Only the audio thread touches Capture. The main thread requests changes.
// Report "muted" only after releasing the input and discarding any in-flight read.
internal class AudioLoop(
    private val open: () -> Capture,
    private val state: (Boolean) -> Unit,
    private val meter: (Int) -> Unit,
    private val clock: () -> Long = System::nanoTime,
    private val waitNanos: (Long) -> Unit = { TimeUnit.NANOSECONDS.sleep(it) }
) {
    @Volatile var muted = false
    @Volatile var stopped = false

    fun send(out: OutputStream) {
        val frame = ShortArray(480)
        val packet = ByteArray(960)
        val silence = ByteArray(960)
        var mic: Capture? = null
        var deadline = 0L
        var inSilence = false
        var peak = 0
        var count = 0
        try {
            while (!stopped) {
                if (muted) {
                    if (!inSilence) {
                        mic?.close()
                        mic = null
                        frame.fill(0)
                        packet.fill(0)
                        peak = 0
                        count = 0
                        meter(0)
                        deadline = clock()
                        inSilence = true
                        state(true)
                    }
                    val delay = deadline - clock()
                    if (delay > 0) waitNanos(delay)
                    if (stopped || !muted) continue
                    out.write(silence)
                    deadline += 10_000_000L
                    val now = clock()
                    if (deadline < now) deadline = now + 10_000_000L
                    continue
                }
                if (mic == null) {
                    mic = open()
                    inSilence = false
                    if (stopped || muted) continue
                    state(false)
                }
                mic.read(frame)
                if (stopped || muted) continue
                for (i in frame.indices) {
                    val v = frame[i].toInt()
                    packet[2*i] = v.toByte()
                    packet[2*i+1] = (v shr 8).toByte()
                    peak = maxOf(peak, abs(v))
                }
                if (stopped || muted) continue
                out.write(packet)
                if (++count == 8) {
                    meter(peak)
                    count = 0
                    peak = 0
                }
            }
        } finally {
            mic?.close()
        }
    }
}
