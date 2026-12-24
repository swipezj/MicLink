package dev.miclink

import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.decoder.Decoder
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

class LinkTest {
    private val payload = ":${"AB".repeat(32)}:${"01".repeat(16)}"

    @Test fun privateOnly() {
        for (ip in listOf("10.0.0.1", "172.20.1.1", "192.168.10.32")) {
            assertEquals(ip, Ticket.parse("ML1:$ip$payload").host.hostAddress)
        }
        for (ip in listOf("192.168.300.2", "hostname", "0.0.0.0", "127.0.0.1", "8.8.8.8", "172.32.0.1")) {
            assertThrows(IllegalArgumentException::class.java) { Ticket.parse("ML1:$ip$payload") }
        }
    }

    @Test fun invalidFields() {
        val ok = "ML1:192.168.0.1$payload"
        for (s in listOf(ok.dropLast(1), "${ok}0", ok.replace('A', 'G'), ok.replace("ML1", "ML2"))) {
            assertThrows(IllegalArgumentException::class.java) { Ticket.parse(s) }
        }
    }

    // Decode the actual terminal output, then run the same TLS client used on Android.
    @Test(timeout = 20000) fun receiverInterop() {
        val exe = System.getenv("MICLINK_RECEIVER")
        assumeTrue(!exe.isNullOrBlank())
        val process = ProcessBuilder(exe, "--bind", "127.0.0.1", "--meter")
            .redirectErrorStream(true).start()
        try {
            val reader = process.inputStream.bufferedReader(Charsets.UTF_8)
            assertTrue(reader.readLine().contains("Meter only"))
            assertTrue(reader.readLine().contains("Scan once"))
            val first = reader.readLine()
            val size = first.length - 8
            val matrix = BitMatrix(size)
            for (row in 0 until (first.length + 1)/2) {
                val line = if (row == 0) first else reader.readLine()
                for (x in 0 until size) {
                    val cell = line[x + 4]
                    val y = 2*row - 4
                    if (y in 0 until size && cell in " ▄") matrix.set(x, y)
                    if (y+1 in 0 until size && cell in " ▀") matrix.set(x, y+1)
                }
            }
            val decoded = Decoder().decode(matrix).text
            val parsed = Ticket.parse(decoded.replace("127.0.0.1", "10.0.0.1"))
            val host = InetAddress.getByName("127.0.0.1")
            fun rejected(t: Ticket): Boolean = runCatching {
                Socket().use { connect(t, it).close() }
            }.isFailure
            assertTrue(rejected(Ticket(host, ByteArray(32), parsed.secret)))
            assertTrue(rejected(Ticket(host, parsed.pin, ByteArray(16))))
            Socket().use { tcp ->
                connect(Ticket(host, parsed.pin, parsed.secret), tcp).use { tls ->
                    assertEquals("TLSv1.3", tls.session.protocol)
                    // 5 seconds muted, longer than the 4 second socket timeout.
                    var sent = 0
                    var opened = 0
                    var released = 0
                    val loop = AudioLoop({
                        opened++
                        object : Capture {
                            override fun read(frame: ShortArray) { frame.fill(0) }
                            override fun close() { released++ }
                        }
                    }, {}, {})
                    loop.send(object : java.io.OutputStream() {
                        override fun write(b: Int) = error("Expected a complete frame")
                        override fun write(b: ByteArray) {
                            tls.outputStream.write(b)
                            sent++
                            if (sent % 25 == 0) assertEquals('.'.code, tls.inputStream.read())
                            if (sent == 25) loop.muted = true
                            if (sent == 525) {
                                assertEquals(1, released)
                                loop.muted = false
                            }
                            if (sent == 550) loop.stopped = true
                        }
                    })
                    assertEquals(2, opened)
                    assertEquals(2, released)
                }
            }
            assertTrue(process.waitFor(5, TimeUnit.SECONDS))
            val log = reader.readText()
            assertTrue(log.contains("Frames 550"))
            assertTrue(log.contains("Closed after 550 frames."))
            assertEquals(0, process.exitValue())
        } finally {
            process.destroyForcibly()
        }
    }
}
