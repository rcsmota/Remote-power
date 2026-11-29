package com.remotepower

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

    /** Envia o magic packet (6×FF + 16×MAC) por UDP broadcast nas portas 9 e 7. */
    suspend fun send(m: Machine) = withContext(Dispatchers.IO) {
        val mac = parseMac(m.mac)
        val payload = ByteArray(6) { 0xFF.toByte() } + ByteArray(16 * 6) { mac[it % 6] }
        val target = InetAddress.getByName(m.broadcast.ifBlank { "255.255.255.255" })
        DatagramSocket().use { s ->
            s.broadcast = true
            for (port in intArrayOf(9, 7)) s.send(DatagramPacket(payload, payload.size, target, port))
        }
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

object Ssh {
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

    suspend fun run(m: Machine, a: PowerAction): SshResult = withContext(Dispatchers.IO) {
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
            return@withContext SshResult(false, "Chave privada inválida ou passphrase errada: ${e.message}")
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
            ch.setCommand(command(m, a))
            // sudo -S lê a palavra-passe do stdin (com chave SSH, só se houver palavra-passe sudo)
            ch.setInputStream(ByteArrayInputStream("${m.password}\n".toByteArray()))
            ch.connect(5000)
            val deadline = System.currentTimeMillis() + 8000
            while (!ch.isClosed && session.isConnected && System.currentTimeMillis() < deadline) Thread.sleep(100)
            val code = ch.exitStatus // -1 se a ligação caiu (a máquina desligou/suspendeu)
            ch.disconnect()
            if (code == 0 || code == -1) SshResult(true, "Comando enviado", repo.captured)
            else SshResult(false, "Comando falhou (código $code). Verifique permissões/sudo.", repo.captured)
        } catch (e: Exception) {
            val msg = e.message.orEmpty()
            SshResult(
                false,
                when {
                    "changed" in msg.lowercase() || "hostkey" in msg.lowercase() ->
                        "A chave SSH do host mudou! Possível ataque. Repor a chave na edição se for legítimo."
                    "auth" in msg.lowercase() -> "Autenticação SSH falhou"
                    else -> "Erro SSH: $msg"
                },
            )
        } finally {
            session.disconnect()
        }
    }
}
