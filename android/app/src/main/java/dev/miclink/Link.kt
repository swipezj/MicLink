package dev.miclink

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

class Ticket(val host: InetAddress, val pin: ByteArray, val secret: ByteArray) {
    companion object {
        fun parse(qr: String): Ticket {
            require(qr.length in 109..118)
            val fields = qr.split(':')
            require(fields.size == 4 && fields[0] == "ML1")
            val parts = fields[1].split('.')
            require(parts.size == 4)
            val ip = InetAddress.getByAddress(parts.map {
                val n = it.toInt()
                require(n in 0..255 && it == n.toString())
                n.toByte()
            }.toByteArray())
            require(ip.isSiteLocalAddress)
            return Ticket(ip, decode(fields[2], 32), decode(fields[3], 16))
        }

        private fun decode(s: String, size: Int): ByteArray {
            require(s.length == size * 2 && s.all { it in "0123456789ABCDEF" })
            return ByteArray(size) { i -> s.substring(2*i, 2*i+2).toInt(16).toByte() }
        }
    }
}

// One ephemeral leaf certificate is trusted, by the SHA-256 digest in the local QR.
// This context is never installed as an application-wide or system-wide default.
private class OnlyThisPc(private val pin: ByteArray) : X509TrustManager {
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
        throw CertificateException("Client certificates are not accepted")
    }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        val cert = chain.firstOrNull() ?: throw CertificateException("No server certificate")
        val actual = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        if (!MessageDigest.isEqual(actual, pin)) throw CertificateException("PC certificate changed")
        cert.checkValidity()
    }
}

fun connect(ticket: Ticket, tcp: Socket): SSLSocket {
    val context = SSLContext.getInstance("TLSv1.3")
    context.init(null, arrayOf(OnlyThisPc(ticket.pin)), null)
    tcp.tcpNoDelay = true
    tcp.soTimeout = 4000
    tcp.connect(InetSocketAddress(ticket.host, 48732), 4000)
    val tls = context.socketFactory.createSocket(tcp, ticket.host.hostAddress, 48732, true) as SSLSocket
    tls.soTimeout = 4000
    tls.enabledProtocols = arrayOf("TLSv1.3")
    tls.startHandshake()
    tls.outputStream.write("ML01".toByteArray() + ticket.secret)
    tls.outputStream.flush()
    if (tls.inputStream.read() != 'O'.code || tls.inputStream.read() != 'K'.code) {
        throw IOException("Pairing rejected")
    }
    return tls
}
