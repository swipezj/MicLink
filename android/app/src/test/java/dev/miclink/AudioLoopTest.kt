package dev.miclink

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.io.OutputStream

class AudioLoopTest {
    private fun sink(writeFrame: (ByteArray) -> Unit) = object : OutputStream() {
        override fun write(b: Int) = error("Expected a complete frame")
        override fun write(b: ByteArray) {
            assertEquals(960, b.size)
            writeFrame(b)
        }
    }

    @Test(timeout = 2000) fun releaseAndMuteAcrossReadsThenReopen() {
        var opens = 0
        var closes = 0
        var reads = 0
        var sent = 0
        var now = 0L
        val stages = mutableListOf<Boolean>()
        lateinit var loop: AudioLoop
        loop = AudioLoop({
            opens++
            object : Capture {
                override fun read(frame: ShortArray) {
                    reads++
                    frame.fill(0x1234)
                    // Request mute while an input read is in flight.
                    if (reads == 2) loop.muted = true
                }
                override fun close() { closes++ }
            }
        }, { muted ->
            if (muted) assertEquals(opens, closes)
            stages.add(muted)
        }, {}, { now }, { now += it })
        loop.send(sink { bytes ->
            when (++sent) {
                1 -> {
                    assertEquals(0x34, bytes[0].toInt())
                    assertEquals(0x12, bytes[1].toInt())
                }
                in 2..101 -> {
                    assertTrue(bytes.all { it == 0.toByte() })
                    assertEquals(2, reads)
                    assertEquals(1, closes)
                    if (sent == 101) loop.muted = false
                }
                else -> {
                    assertEquals(2, opens)
                    assertEquals(0x34, bytes[0].toInt())
                    loop.stopped = true
                }
            }
        })
        assertEquals(990_000_000L, now)
        assertEquals(2, closes)
        assertEquals(listOf(false, true, false), stages)
    }

    @Test(timeout = 2000) fun stopDuringReadNeverSendsTheFrame() {
        var released = false
        lateinit var loop: AudioLoop
        loop = AudioLoop({ object : Capture {
            override fun read(frame: ShortArray) { loop.stopped = true }
            override fun close() { released = true }
        } }, {}, {})
        loop.send(sink { fail("Unexpected output after stop") })
        assertTrue(released)
    }

    @Test(timeout = 2000) fun disconnectReleasesMicrophone() {
        var released = false
        val loop = AudioLoop({ object : Capture {
            override fun read(frame: ShortArray) = Unit
            override fun close() { released = true }
        } }, {}, {})
        assertThrows(IOException::class.java) {
            loop.send(sink { throw IOException("Disconnected") })
        }
        assertTrue(released)
    }

    @Test(timeout = 2000) fun startingMutedKeepsInputClosed() {
        val loop = AudioLoop({ error("Mic must not open") }, {}, {})
        loop.muted = true
        loop.send(sink { assertTrue(it.all { b -> b == 0.toByte() }); loop.stopped = true })
    }
}
