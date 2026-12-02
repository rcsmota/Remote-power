package com.remotepower

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class OsType { LINUX, WINDOWS }

enum class AuthMode { PASSWORD, KEY }

enum class Status { UNKNOWN, ON, OFF }

data class Machine(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val mac: String = "",
    val host: String = "",
    val broadcast: String = "255.255.255.255",
    val wolPort: Int = 9,
    val os: OsType = OsType.LINUX,
    val sshPort: Int = 22,
    val user: String = "",
    val password: String = "",
    val useSudo: Boolean = true,
    val auth: AuthMode = AuthMode.PASSWORD,
    /** Chave privada em texto (OpenSSH/PEM). */
    val privateKey: String = "",
    val passphrase: String = "",
    /** Chave pública do host (base64), guardada no primeiro contacto (TOFU). */
    val hostKey: String? = null,
) {
    fun toJson() = JSONObject().apply {
        put("id", id); put("name", name); put("mac", mac); put("host", host)
        put("broadcast", broadcast); put("wolPort", wolPort); put("os", os.name); put("sshPort", sshPort)
        put("user", user); put("password", password); put("useSudo", useSudo)
        put("auth", auth.name); put("privateKey", privateKey); put("passphrase", passphrase)
        put("hostKey", hostKey ?: JSONObject.NULL)
    }

    companion object {
        fun fromJson(o: JSONObject) = Machine(
            id = o.getString("id"),
            name = o.optString("name"),
            mac = o.optString("mac"),
            host = o.optString("host"),
            broadcast = o.optString("broadcast", "255.255.255.255"),
            wolPort = o.optInt("wolPort", 9),
            os = runCatching { OsType.valueOf(o.optString("os")) }.getOrDefault(OsType.LINUX),
            sshPort = o.optInt("sshPort", 22),
            user = o.optString("user"),
            password = o.optString("password"),
            useSudo = o.optBoolean("useSudo", true),
            auth = runCatching { AuthMode.valueOf(o.optString("auth")) }.getOrDefault(AuthMode.PASSWORD),
            privateKey = o.optString("privateKey"),
            passphrase = o.optString("passphrase"),
            hostKey = if (o.isNull("hostKey")) null else o.optString("hostKey"),
        )

        fun listToJson(l: List<Machine>) = JSONArray().also { a -> l.forEach { a.put(it.toJson()) } }.toString()
        fun listFromJson(s: String): List<Machine> {
            val a = JSONArray(s)
            return List(a.length()) { fromJson(a.getJSONObject(it)) }
        }
    }
}
