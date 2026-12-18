package com.example.myvpn

object HevBridge {
    init {
        System.loadLibrary("hev-socks5-tunnel")
    }

    external fun startTunnel(tunFd: Int, configPath: String): Int

    /** Returns true while the native Hev tunnel entry point is still running. */
    external fun isTunnelRunning(): Boolean
}
