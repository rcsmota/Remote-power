package com.remotepower

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.UserInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Base64

object Wol {
    fun parseMac(mac: String): ByteArray {
        val hex = mac.trim().replace(Regex("[:\\-.]"), "")
        require(hex.length == 12 && hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            "MAC inválido: $mac"
        }
        return ByteArray(6) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    /** Rede VPN ativa, se existir. */
    @Suppress("DEPRECATION")
    private fun vpnNetwork(ctx: Context): android.net.Network? {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return cm.allNetworks.firstOrNull {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
    }

    /**
     * Envia o magic packet (6×FF + 16×MAC) por UDP, 3 vezes (200 ms entre cada), para o broadcast
     * e também em unicast para o IP da máquina, nas portas configurada/9/7. Se houver uma VPN ativa,
     * o socket é ligado explicitamente a ela (evita que o pacote saia pelo 5G/Wi-Fi).
     * Devolve uma descrição do que foi enviado.
     */
    suspend fun send(m: Machine, ctx: Context): String = withContext(Dispatchers.IO) {
        val mac = parseMac(m.mac)
        val payload = ByteArray(6) { 0xFF.toByte() } + ByteArray(16 * 6) { mac[it % 6] }
        val dest = m.broadcast.ifBlank { "255.255.255.255" }
        val targets = buildList {
            add(InetAddress.getByName(dest))
            if (Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(m.host.trim()) && m.host.trim() != dest) {
                add(InetAddress.getByName(m.host.trim()))
            }
        }
        val ports = (listOf(m.wolPort) + listOf(9, 7)).distinct()
        val vpn = vpnNetwork(ctx)
        var via = "rede padrão"
        DatagramSocket().use { s ->
            s.broadcast = true
            if (vpn != null) {
                try { vpn.bindSocket(s); via = "VPN" } catch (e: Exception) { via = "rede padrão (falha a usar a VPN: ${e.message})" }
            }
            repeat(3) { i ->
                for (t in targets) for (port in ports) s.send(DatagramPacket(payload, payload.size, t, port))
                if (i < 2) kotlinx.coroutines.delay(200)
            }
        }
        "${targets.joinToString("+") { it.hostAddress!! }} porta ${ports.joinToString("/")}, 3×, via $via"
    }
}

object Probe {
    private fun tcp(host: String, port: Int, timeoutMs: Int) = try {
        Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs); true }
    } catch (e: java.net.ConnectException) {
        true // "connection refused" => o host respondeu, logo está ligado
    } catch (_: Exception) {
        false
    }

    /** Ligado = ICMP ou qualquer das portas comuns (SSH, SMB, RDP) responde. */
    suspend fun isUp(m: Machine): Boolean = withContext(Dispatchers.IO) {
        if (m.host.isBlank()) return@withContext false
        coroutineScope {
            val checks = listOf(
                async { runCatching { InetAddress.getByName(m.host).isReachable(1500) }.getOrDefault(false) },
            ) + listOf(m.sshPort, 445, 3389).distinct().map { p -> async { tcp(m.host, p, 1500) } }
            checks.awaitAll().any { it }
        }
    }
}

enum class PowerAction { SHUTDOWN, SUSPEND }

data class SshResult(val ok: Boolean, val message: String, val learnedHostKey: String? = null)

data class ExecResult(val exit: Int, val out: String, val learnedHostKey: String?, val error: String? = null)

data class MacInfo(val mac: String?, val os: OsType?, val learnedHostKey: String?, val error: String? = null)

object Ssh {
    private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    private val MAC_RE = Regex("([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}")

    fun command(m: Machine, a: PowerAction): String = when (m.os) {
        OsType.LINUX -> {
            val c = if (a == PowerAction.SHUTDOWN) "systemctl poweroff" else "systemctl suspend"
            if (m.useSudo && m.user != "root") "sudo -S -p '' $c" else c
        }
        // Nota: se a hibernação estiver ativa no Windows, "suspender" hiberna. Ver README.
        OsType.WINDOWS ->
            if (a == PowerAction.SHUTDOWN) "shutdown /s /t 0"
            else "rundll32.exe powrprof.dll,SetSuspendState 0,1,0"
    }

    /** TOFU: aceita a chave no 1.º contacto; se mudar depois, recusa a ligação. */
    private class PinnedRepo(private val pinned: String?) : HostKeyRepository {
        var captured: String? = null
        override fun check(host: String?, key: ByteArray): Int {
            val b64 = Base64.getEncoder().encodeToString(key)
            return when {
                pinned == null -> { captured = b64; HostKeyRepository.OK }
                pinned == b64 -> HostKeyRepository.OK
                else -> HostKeyRepository.CHANGED
            }
        }
        override fun add(hostkey: HostKey?, ui: UserInfo?) {}
        override fun remove(host: String?, type: String?) {}
        override fun remove(host: String?, type: String?, key: ByteArray?) {}
        override fun getKnownHostsRepositoryID() = "pinned"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
    }

    private fun friendly(e: Exception): String {
        val msg = e.message.orEmpty()
        return when {
            "changed" in msg.lowercase() || "hostkey" in msg.lowercase() ->
                "A chave SSH do host mudou! Possível ataque. Repor a chave na edição se for legítimo."
            "auth" in msg.lowercase() -> "Autenticação SSH falhou"
            else -> "Erro SSH: $msg"
        }
    }

    /** Executa um comando por SSH. `exit` = -1 se a ligação caiu (máquina desligou/suspendeu). */
    suspend fun exec(m: Machine, cmd: String, stdin: String?, waitMs: Long = 8000): ExecResult = withContext(Dispatchers.IO) {
        val repo = PinnedRepo(m.hostKey)
        val jsch = JSch()
        jsch.hostKeyRepository = repo
        try {
            if (m.auth == AuthMode.KEY) {
                jsch.addIdentity(
                    "remote-power-key",
                    m.privateKey.trim().toByteArray() + "\n".toByteArray(),
                    null,
                    m.passphrase.takeIf { it.isNotEmpty() }?.toByteArray(),
                )
            }
        } catch (e: Exception) {
            return@withContext ExecResult(-2, "", null, "Chave privada inválida ou passphrase errada: ${e.message}")
        }
        val session = jsch.getSession(m.user, m.host, m.sshPort)
        try {
            if (m.auth == AuthMode.PASSWORD) session.setPassword(m.password)
            session.setConfig("StrictHostKeyChecking", "yes")
            session.setConfig(
                "PreferredAuthentications",
                if (m.auth == AuthMode.KEY) "publickey" else "password,keyboard-interactive",
            )
            session.connect(8000)
            val ch = session.openChannel("exec") as ChannelExec
            ch.setCommand(cmd)
            ch.setInputStream(ByteArrayInputStream((stdin ?: "").toByteArray()))
            val out = java.io.ByteArrayOutputStream()
            ch.setOutputStream(out)
            ch.connect(5000)
            val deadline = System.currentTimeMillis() + waitMs
            while (!ch.isClosed && session.isConnected && System.currentTimeMillis() < deadline) Thread.sleep(100)
            val code = ch.exitStatus
            ch.disconnect()
            ExecResult(code, out.toString(Charsets.UTF_8.name()), repo.captured)
        } catch (e: Exception) {
            ExecResult(-2, "", repo.captured, friendly(e))
        } finally {
            session.disconnect()
        }
    }

    suspend fun run(m: Machine, a: PowerAction): SshResult {
        // sudo -S lê a palavra-passe do stdin (com chave SSH, só se houver palavra-passe sudo)
        val r = exec(m, command(m, a), "${m.password}\n")
        return when {
            r.error != null -> SshResult(false, r.error, r.learnedHostKey)
            r.exit == 0 || r.exit == -1 -> SshResult(true, "Comando enviado", r.learnedHostKey)
            else -> SshResult(false, "Comando falhou (código ${r.exit}). Verifique permissões/sudo.", r.learnedHostKey)
        }
    }

    /** Lê o MAC da interface com o IP da máquina (Linux, depois Windows). */
    suspend fun fetchMac(m: Machine): MacInfo {
        val ip = m.host.trim()
        val isIp = IPV4.matches(ip)
        val linux = if (isIp)
            "dev=$(ip -o -4 addr show | awk -v ip='$ip' '\$4 ~ \"^\"ip\"/\" {print \$2; exit}'); cat /sys/class/net/\$dev/address"
        else "cat /sys/class/net/$(ip route show default | awk '{print $5; exit}')/address"
        val win = if (isIp)
            "powershell -NoProfile -Command \"(Get-NetIPAddress -IPAddress '$ip' | Get-NetAdapter).MacAddress\""
        else
            "powershell -NoProfile -Command \"(Get-NetAdapter | Where-Object Status -eq Up | Select-Object -First 1).MacAddress\""

        val r1 = exec(m, linux, null)
        if (r1.error != null) return MacInfo(null, null, r1.learnedHostKey, r1.error)
        MAC_RE.find(r1.out)?.let { return MacInfo(it.value.replace('-', ':').uppercase(), OsType.LINUX, r1.learnedHostKey) }
        val key = r1.learnedHostKey ?: m.hostKey
        val r2 = exec(m.copy(hostKey = key), win, null)
        if (r2.error != null) return MacInfo(null, null, key, r2.error)
        MAC_RE.find(r2.out)?.let { return MacInfo(it.value.replace('-', ':').uppercase(), OsType.WINDOWS, key) }
        return MacInfo(null, null, key, "Não foi possível obter o MAC (a interface não foi encontrada)")
    }
}
