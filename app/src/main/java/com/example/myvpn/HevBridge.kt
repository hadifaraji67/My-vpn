package com.example.myvpn

object HevBridge {
    init {
        System.loadLibrary("hev")
    }

    external fun startTunnel(tunFd: Int, configPath: String): Int
}
