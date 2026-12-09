package com.landrop.app

import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket

object NetworkUtils {
    fun getLocalWifiIp(): String {
        val candidates = mutableListOf<Pair<Int, String>>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return "127.0.0.1"
            for (ni in interfaces) {
                if (!ni.isUp || ni.isLoopback) continue
                val name = ni.name.lowercase()
                val scoreBase = when {
                    name.startsWith("wlan") -> 100
                    name.startsWith("ap") -> 80
                    name.startsWith("eth") -> 60
                    else -> 20
                }
                for (addr in ni.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (ip.startsWith("169.254.")) continue
                        val subnetScore = if (ip.startsWith("192.168.")) 15 else 5
                        candidates.add((scoreBase + subnetScore) to ip)
                    }
                }
            }
        } catch (_: Exception) {
        }
        return candidates.maxByOrNull { it.first }?.second ?: "127.0.0.1"
    }

    fun findAvailablePort(preferred: Int = 8765): Int {
        for (p in preferred until preferred + 25) {
            try {
                ServerSocket(p).use { return p }
            } catch (_: Exception) {
            }
        }
        return preferred
    }
}
