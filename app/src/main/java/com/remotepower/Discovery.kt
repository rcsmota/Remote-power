package com.remotepower

import android.content.Context
import android.net.ConnectivityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

data class Found(
    val ip: String,
    val hostname: String?,
    val mac: String?,
    val ports: Set<Int>,
    val os: OsType,
)

data class Subnet(val ip: String, val prefix: Int) {
    private fun toInt(a: String) = a.split(".").fold(0L) { acc, p -> acc * 256 + p.toLong() }
    private fun toStr(v: Long) = (3 downTo 0).joinToString(".") { ((v shr (it * 8)) and 255).toString() }
    private val mask get() = (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
    val network get() = toInt(ip) and mask
    val broadcast get() = toStr(network or mask.inv() and 0xFFFFFFFFL)
    fun hosts(): List<String> =
        ((network + 1) until (network or mask.inv() and 0xFFFFFFFFL)).map { toStr(it) }.filter { it != ip }
}

object Discovery {
    private val PORTS = listOf(22, 445, 3389, 135, 80, 443)

    /** Sub-rede IPv4 da rede ativa (Wi-Fi/Ethernet). Limita a /22 (1022 hosts). */
    fun localSubnet(ctx: Context): Subnet? {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val lp = cm.getLinkProperties(cm.activeNetwork ?: return null) ?: return null
        val la = lp.linkAddresses.firstOrNull { it.address is Inet4Address && !it.address.isLoopbackAddress } ?: return null
        return Subnet(la.address.hostAddress!!, maxOf(la.prefixLength, 22))
    }

    /** Devolve true se respondeu ou recusou a ligação (ambos significam que o host existe). */
    private fun tcp(ip: String, port: Int, timeout: Int): Boolean? = try {
        Socket().use { it.connect(InetSocketAddress(ip, port), timeout); true }
    } catch (_: java.net.ConnectException) {
        false // recusado: host vivo, porta fechada
    } catch (_: Exception) {
        null // timeout/sem rota
    }

    fun scan(subnet: Subnet): Flow<Found> = channelFlow {
        val sem = Semaphore(32)
        val arp = readArp()
        coroutineScope {
            subnet.hosts().forEach { ip ->
                launch(Dispatchers.IO) {
                    sem.withPermit {
                        val res = PORTS.map { p -> async { p to tcp(ip, p, 500) } }.awaitAll()
                        val open = res.filter { it.second == true }.map { it.first }.toSet()
                        val alive = res.any { it.second != null } ||
                            runCatching { InetAddress.getByName(ip).isReachable(400) }.getOrDefault(false)
                        if (!alive) return@withPermit
                        val nb = nbstat(ip)
                        val host = nb?.first ?: reverseDns(ip)
                        val mac = nb?.second ?: arp[ip] ?: readArp()[ip]
                        val os = if (22 !in open && (445 in open || 3389 in open || 135 in open)) OsType.WINDOWS else OsType.LINUX
                        send(Found(ip, host, mac, open, os))
                    }
                }
            }
        }
        awaitClose { }
    }

    private suspend fun reverseDns(ip: String): String? = coroutineScope {
        val d = async(Dispatchers.IO) { runCatching { InetAddress.getByName(ip).canonicalHostName }.getOrNull() }
        withTimeoutOrNull(1200) { d.await() }?.takeIf { it != ip }
    }

    /** Tabela ARP (só funciona em Android ≤ 9; nas versões novas devolve vazio). */
    private fun readArp(): Map<String, String> = runCatching {
        File("/proc/net/arp").readLines().drop(1).mapNotNull { l ->
            val f = l.trim().split(Regex("\\s+"))
            if (f.size >= 4 && f[3] != "00:00:00:00:00:00" && f[2] != "0x0") f[0] to f[3].uppercase() else null
        }.toMap()
    }.getOrDefault(emptyMap())

    /** NetBIOS node status (UDP 137): devolve (nome, MAC) de máquinas Windows/Samba. */
    private fun nbstat(ip: String): Pair<String?, String>? = try {
        val q = ByteArray(50)
        q[0] = 0x13; q[1] = 0x37       // transaction id
        q[5] = 1                        // 1 pergunta
        q[12] = 0x20
        "CKAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA".forEachIndexed { i, c -> q[13 + i] = c.code.toByte() }
        q[46] = 0x00; q[47] = 0x21; q[48] = 0x00; q[49] = 0x01   // tipo NBSTAT, classe IN
        DatagramSocket().use { s ->
            s.soTimeout = 600
            s.send(DatagramPacket(q, q.size, InetAddress.getByName(ip), 137))
            val buf = ByteArray(1024)
            val p = DatagramPacket(buf, buf.size)
            s.receive(p)
            val n = buf[56].toInt() and 0xFF
            val macOff = 57 + 18 * n
            if (n == 0 || p.length < macOff + 6) null
            else {
                val mac = (0 until 6).joinToString(":") { "%02X".format(buf[macOff + it]) }
                val name = String(buf, 57, 15, Charsets.US_ASCII).trim().takeIf { it.isNotEmpty() }
                if (mac == "00:00:00:00:00:00") null else name to mac
            }
        }
    } catch (_: Exception) {
        null
    }
}
