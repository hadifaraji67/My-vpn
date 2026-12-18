package com.example.myvpn

import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

object ProxyTester {

    fun testThroughSocks(
        socksHost: String = "127.0.0.1",
        socksPort: Int = 10808,
        targetHost: String = "api.ipify.org",
        targetPort: Int = 443,
        timeoutMs: Int = 8000
    ): String {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(socksHost, socksPort), timeoutMs)
            socket.soTimeout = timeoutMs

            val out = socket.getOutputStream()
            val input = DataInputStream(socket.getInputStream())

            // 1) SOCKS5 greeting (no auth)
            out.write(byteArrayOf(0x05, 0x01, 0x00))
            out.flush()

            val ver = input.readUnsignedByte()
            val method = input.readUnsignedByte()
            if (ver != 5 || method != 0) {
                throw IllegalStateException("SOCKS5 handshake failed: ver=$ver method=$method")
            }

            // 2) CONNECT request with domain name (remote DNS)
            val hostBytes = targetHost.toByteArray(Charsets.US_ASCII)
            val req = ByteArray(7 + hostBytes.size)
            req[0] = 0x05.toByte() // VER
            req[1] = 0x01.toByte() // CMD = CONNECT
            req[2] = 0x00.toByte() // RSV
            req[3] = 0x03.toByte() // ATYP = DOMAINNAME
            req[4] = hostBytes.size.toByte()
            System.arraycopy(hostBytes, 0, req, 5, hostBytes.size)
            val idx = 5 + hostBytes.size
            req[idx] = ((targetPort shr 8) and 0xFF).toByte()
            req[idx + 1] = (targetPort and 0xFF).toByte()
            out.write(req)
            out.flush()

            // 3) Read reply
            val rVer = input.readUnsignedByte()
            val rep = input.readUnsignedByte()
            input.readUnsignedByte() // RSV
            val atyp = input.readUnsignedByte()

            if (rVer != 5) throw IllegalStateException("Invalid SOCKS5 reply version: $rVer")
            if (rep != 0) {
                val meaning = when (rep) {
                    1 -> "general failure"
                    2 -> "connection not allowed by ruleset"
                    3 -> "network unreachable"
                    4 -> "host unreachable"
                    5 -> "connection refused"
                    6 -> "TTL expired"
                    7 -> "command not supported"
                    8 -> "address type not supported"
                    else -> "code $rep"
                }
                throw IllegalStateException("SOCKS5 CONNECT failed: $meaning ($rep)")
            }

            // Consume BND.ADDR + BND.PORT
            when (atyp) {
                1 -> input.readFully(ByteArray(4))
                3 -> {
                    val len = input.readUnsignedByte()
                    input.readFully(ByteArray(len))
                }
                4 -> input.readFully(ByteArray(16))
                else -> throw IllegalStateException("Unknown ATYP: $atyp")
            }
            input.readUnsignedShort()

            // 4) Verify a real HTTPS request through the proxy, not just a TCP port.
            val tlsSocket = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(socket, targetHost, targetPort, true) as SSLSocket
            tlsSocket.use { tls ->
                tls.soTimeout = timeoutMs
                tls.startHandshake()
                val httpReq = "GET / HTTP/1.1\r\n" +
                    "Host: $targetHost\r\n" +
                    "User-Agent: MyVPN/1.1\r\n" +
                    "Accept: text/plain\r\n" +
                    "Connection: close\r\n\r\n"
                tls.outputStream.write(httpReq.toByteArray(Charsets.US_ASCII))
                tls.outputStream.flush()
                val response = tls.inputStream.bufferedReader(Charsets.UTF_8).readText()
                val headerEnd = response.indexOf("\r\n\r\n")
                if (headerEnd < 0) throw IllegalStateException("Malformed HTTPS response")
                val statusLine = response.substringBefore("\r\n")
                if (!statusLine.contains(" 200 ")) {
                    throw IllegalStateException("HTTPS health endpoint returned: $statusLine")
                }
                val body = response.substring(headerEnd + 4).trim()
                if (!body.matches(Regex("^[0-9a-fA-F:.]{3,64}$"))) {
                    throw IllegalStateException("Unexpected HTTPS health response")
                }
                return body
            }
        }
    }
}
