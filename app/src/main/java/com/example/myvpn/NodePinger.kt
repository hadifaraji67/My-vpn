package com.example.myvpn

import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object NodePinger {

    data class Result(
        val linkIndex: Int,
        val address: String,
        val port: Int,
        val protocol: String,
        val pingMs: Long?,
        // success means TCP port reachable only; it does NOT prove proxy handshake or internet access.
        val success: Boolean,
        val state: State
    ) {
        enum class State { INVALID_CONFIG, PORT_CLOSED, TCP_PORT_OPEN }
    }

    fun pingAll(sortedLinks: List<String>, timeoutMs: Int = 3000): List<Result> {
        if (sortedLinks.isEmpty()) return emptyList()

        val executor = Executors.newFixedThreadPool(minOf(16, sortedLinks.size))
        val results = mutableListOf<Result>()
        val latch = CountDownLatch(sortedLinks.size)

        sortedLinks.forEachIndexed { idx, link ->
            executor.submit {
                try {
                    val proto = ConfigBuilder.protocolName(link)
                    val ap = ConfigBuilder.extractAddressPort(link)
                    if (ap == null) {
                        synchronized(results) {
                            results.add(Result(idx, "?", 0, proto, null, false, Result.State.INVALID_CONFIG))
                        }
                    } else {
                        val start = System.currentTimeMillis()
                        try {
                            Socket().use { s ->
                                s.connect(InetSocketAddress(ap.first, ap.second), timeoutMs)
                            }
                            val ms = System.currentTimeMillis() - start
                            synchronized(results) {
                                results.add(Result(idx, ap.first, ap.second, proto, ms, true, Result.State.TCP_PORT_OPEN))
                            }
                        } catch (e: Throwable) {
                            synchronized(results) {
                                results.add(Result(idx, ap.first, ap.second, proto, null, false, Result.State.PORT_CLOSED))
                            }
                        }
                    }
                } finally {
                    latch.countDown()
                }
            }
        }

        latch.await((timeoutMs + 1500).toLong(), TimeUnit.MILLISECONDS)
        executor.shutdownNow()
        return results.sortedWith(compareBy({ !it.success }, { it.pingMs ?: Long.MAX_VALUE }))
    }
}
