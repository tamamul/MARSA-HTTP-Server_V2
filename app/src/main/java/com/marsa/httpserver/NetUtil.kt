package com.marsa.httpserver

import java.net.Inet4Address
import java.net.NetworkInterface

object NetUtil {
    /** IP lokal IPv4 (WiFi / hotspot). Null jika tidak terhubung ke jaringan. */
    fun localIp(): String? {
        return try {
            val found = ArrayList<Pair<String, String>>()
            val nets = NetworkInterface.getNetworkInterfaces() ?: return null
            for (ni in nets.asSequence()) {
                if (!ni.isUp || ni.isLoopback) continue
                for (addr in ni.inetAddresses.asSequence()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        found.add(ni.name to (addr.hostAddress ?: continue))
                    }
                }
            }
            val preferred = found.firstOrNull {
                it.first.startsWith("wlan") || it.first.startsWith("ap") || it.first.startsWith("swlan")
            }
            (preferred ?: found.firstOrNull())?.second
        } catch (e: Exception) {
            null
        }
    }
}
