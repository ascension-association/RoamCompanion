package org.ascensionassociation.roamcompanion

import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import org.json.JSONException
import org.json.JSONObject

/**
 * What the QR code in the FLTR app carries:
 *
 *     roamcompanion://link?pin=sha256%2F<base64>&token=<64 hex>&url=https%3A%2F%2F192.168.1.1%3A8443
 */
data class LinkCode(val url: String, val token: String, val pin: String) {
    val host: String get() = URI(url).host

    companion object {
        private val TOKEN = Regex("[0-9a-f]{64}")

        fun parse(raw: String): LinkCode {
            val text = raw.trim()
            if (text.startsWith("fltr://pair")) {
                throw Refused("That code pairs a parent’s phone. In the FLTR app, open the person’s page and tap Add a phone.")
            }
            if (!text.startsWith("roamcompanion://link?")) throw Refused("That isn’t a Roam Companion code.")
            val values = text.substringAfter('?').split('&').associate {
                it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
            }
            val url = values["url"].orEmpty().trimEnd('/')
            val uri = runCatching { URI(url) }.getOrNull()
            val pin = values["pin"].orEmpty()
            val pinned = runCatching { Base64.getDecoder().decode(pin.removePrefix("sha256/")).size }.getOrDefault(0)
            if (uri?.scheme != "https" || uri.host.isNullOrEmpty() || !pin.startsWith("sha256/") || pinned != 32 ||
                !TOKEN.matches(values["token"].orEmpty())
            ) {
                throw Refused("That code is damaged. Scan it again.")
            }
            return LinkCode(url, values.getValue("token"), pin)
        }
    }
}

/** This phone's link to the family's appliance. */
data class Link(
    val url: String,
    val pin: String,
    val phone: String,
    val token: String,
    val familyKey: String,
    /** The last rules accepted. Read back, they're checked again. */
    val rules: SignedRules,
    /** Released already; the appliance hasn't heard yet. */
    val released: Boolean = false,
) {
    fun toJson() = JSONObject()
        .put("url", url).put("pin", pin).put("phone", phone).put("token", token)
        .put("family_key", familyKey).put("rules", rules.toJson()).put("released", released)

    // The token stays out of logs.
    override fun toString() = "Link(url=$url, phone=$phone, released=$released)"

    companion object {
        fun from(o: JSONObject) = Link(
            o.getString("url"), o.getString("pin"), o.getString("phone"), o.getString("token"),
            o.getString("family_key"), SignedRules.from(o.getJSONObject("rules")), o.optBoolean("released"),
        )
    }
}

/** Keeps the link in [file], where it can be read before the phone is first unlocked. */
class LinkStore(private val file: File) {
    @Synchronized
    fun load(): Link? = if (file.exists()) runCatching { Link.from(JSONObject(file.readText())) }.getOrNull() else null

    @Synchronized
    fun save(link: Link) = file.replaceWith(link.toJson().toString())

    /** Changes the link if it's still [phone]'s: a sync that ends late mustn't undo a new link. */
    @Synchronized
    fun update(phone: String, change: (Link) -> Link): Boolean {
        val now = load()?.takeIf { it.phone == phone } ?: return false
        save(change(now))
        return true
    }

    @Synchronized
    fun clear(phone: String) {
        if (load()?.phone == phone) file.delete()
    }
}

/** The appliance answered, but not with what was asked for. */
class AnswerException(val code: Int, message: String) : IOException(message)

/** The few requests a linked phone makes of the appliance, which it knows by its certificate's [pin]. */
class Appliance(private val url: String, private val pin: String, private val token: String) {

    /** Trades a link code for this phone's own key; [token] is the code's. */
    fun link(name: String, version: String): Link {
        val o = post("companion/link", JSONObject().put("name", name).put("app_version", version), READ_MS)
        return try {
            Link(url, pin, o.getString("id"), o.getString("token"), o.getString("family_key"), SignedRules.from(o.getJSONObject("rules")))
        } catch (e: JSONException) {
            throw AnswerException(200, "FLTR's answer can't be read: ${e.message}")
        }
    }

    /** Checks in, and returns the rules once they're newer than [have], or after [waitSeconds]. */
    fun sync(have: Long, waitSeconds: Int, version: String, protected: Boolean, canLock: Boolean): SignedRules {
        val body = JSONObject().put("version", have).put("wait_seconds", waitSeconds)
            .put("app_version", version).put("protected", protected).put("can_lock", canLock)
        val o = post("companion/sync", body, waitSeconds * 1000 + READ_MS)
        return try {
            SignedRules.from(o.getJSONObject("rules"))
        } catch (e: JSONException) {
            throw AnswerException(200, "FLTR's answer can't be read: ${e.message}")
        }
    }

    /** Tells the appliance this phone is released; its key stops working. */
    fun released() {
        post("companion/sync", JSONObject().put("released", true), READ_MS)
    }

    private fun post(path: String, body: JSONObject, readMs: Int): JSONObject {
        val c = URL("$url/api/v1/$path").openConnection() as HttpsURLConnection
        try {
            c.sslSocketFactory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(PinnedTrust(pin)), null) }.socketFactory
            // The certificate has no useful name; the pin, checked above, is stricter.
            c.setHostnameVerifier { _, _ -> true }
            c.connectTimeout = CONNECT_MS
            c.readTimeout = readMs
            c.instanceFollowRedirects = false
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.use { String(it.readBytes()) }.orEmpty()
            val answer = runCatching { JSONObject(text) }.getOrNull()
            if (code !in 200..299 || answer == null) {
                throw AnswerException(code, answer?.optString("error").orEmpty().ifEmpty { "FLTR answered with HTTP $code." })
            }
            return answer
        } finally {
            c.disconnect()
        }
    }

    private companion object {
        const val CONNECT_MS = 6_000
        const val READ_MS = 15_000
    }
}

/** Trusts one public key, whatever the certificate says: `sha256/` and the base64 SHA-256 of it. */
private class PinnedTrust(private val pin: String) : X509TrustManager {
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val key = chain?.firstOrNull()?.publicKey ?: throw CertificateException("no certificate")
        val hash = MessageDigest.getInstance("SHA-256").digest(key.encoded)
        val expected = Base64.getDecoder().decode(pin.removePrefix("sha256/"))
        if (!MessageDigest.isEqual(hash, expected)) throw CertificateException("not this family's appliance")
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException("unused")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
