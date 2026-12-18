package com.example.myvpn

object HevBridge {
    init {
        System.loadLibrary("hev-socks5-tunnel")
    }

    external fun startTunnel(tunFd: Int, configPath: String): Int
}
