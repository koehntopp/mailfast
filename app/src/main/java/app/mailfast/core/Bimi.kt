package app.mailfast.core

import android.util.Base64
import okhttp3.HttpUrl

/**
 * Company logos (BIMI). Fastmail checks the sender and the logo's certificate when a message arrives, and writes both
 * the verdict and the logo into its headers. It removes any copies of those headers that the sender put there.
 */
object Bimi {
    const val VERDICT = "header:Authentication-Results:asText:all"
    const val LOGO = "header:BIMI-Indicator:asRaw"
    private const val LARGEST = 200_000

    /** Here the domain says nothing about the person who writes. */
    private val PROVIDER_NAMES = setOf("gmail", "googlemail", "outlook", "hotmail", "yahoo", "ymail", "icloud", "aol", "gmx", "protonmail", "posteo")
    private val PROVIDERS = setOf("live.com", "live.de", "msn.com", "me.com", "mac.com", "web.de", "t-online.de", "freenet.de", "arcor.de", "online.de", "mail.de",
        "mail.com", "mailbox.org", "proton.me", "pm.me", "fastmail.com", "fastmail.fm", "zoho.com", "yandex.com", "yandex.ru", "mail.ru", "qq.com", "163.com")

    /** Names the logo this message may carry, or null unless Fastmail itself vouches for the sender and the logo. */
    fun brand(headers: List<String>, from: List<Address>): String? {
        val (sender, results) = checked(headers, from) ?: return null
        val dmarc = results.of("dmarc")
        val bimi = results.of("bimi")
        if (dmarc.value("dmarc") != "pass" || dmarc.value("header.from") != sender) return null
        // Without a certificate anyone could publish somebody else's logo for a lookalike domain.
        if (bimi.value("bimi") != "pass" || bimi.value("policy.authority") != "pass") return null
        val domain = bimi.value("header.d") ?: return null
        if (sender != domain && !sender.endsWith(".$domain")) return null
        return "${bimi.value("header.selector") ?: "default"}._bimi.$domain"
    }

    /**
     * The website that belongs to the sender, or null unless Fastmail confirmed the sender's domain. Always the main domain:
     * a name made up for one recipient would otherwise tell the sender that the mail arrived.
     */
    fun site(headers: List<String>, from: List<Address>): String? {
        val (sender, results) = checked(headers, from) ?: return null
        val main = mainDomain(sender) ?: return null
        if (main in PROVIDERS || main.substringBefore('.') in PROVIDER_NAMES) return null
        val dmarc = results.of("dmarc")
        val confirmed = when (dmarc.value("dmarc")) {
            "pass" -> dmarc.value("header.from") == sender
            "fail" -> false
            // No policy published. A signature by the same company says as much.
            else -> results.filter { it.startsWith("dkim=pass", true) }.any { r -> r.lowercase().split(' ').value("header.d")?.let(::mainDomain) == main }
        }
        return main.takeIf { confirmed }
    }

    private fun mainDomain(host: String) = try { HttpUrl.Builder().scheme("https").host(host).build().topPrivateDomain() }
        catch (_: IllegalArgumentException) { null } catch (_: IllegalStateException) { null } // the list of main domains is missing: no icon, but the mail must arrive

    private fun List<String>.of(method: String) = firstOrNull { it.startsWith("$method=", ignoreCase = true) }?.lowercase()?.split(' ').orEmpty()
    private fun List<String>.value(key: String) = firstOrNull { it.startsWith("$key=") }?.substringAfter('=')

    /** The sender's domain, and what Fastmail itself found out about the message. */
    private fun checked(headers: List<String>, from: List<Address>): Pair<String, List<String>>? {
        val sender = from.singleOrNull()?.email?.substringAfterLast('@', "")?.lowercase()?.ifEmpty { null } ?: return null
        val parsed = headers.map(::parts)
        // Fastmail's own headers are always the first ones. Whatever follows them may have been written by anyone.
        val host = parsed.firstOrNull()?.firstOrNull()?.substringBefore(' ')?.lowercase() ?: return null
        if (!host.endsWith(".messagingengine.com")) return null
        return sender to parsed.takeWhile { it.first().substringBefore(' ').lowercase() == host }.flatMap { it.drop(1) }
    }

    /** Splits a header at its semicolons, leaving out comments and quoted text, which could contain anything. */
    private fun parts(header: String): List<String> {
        val out = mutableListOf(StringBuilder())
        var depth = 0
        var quoted = false
        var i = 0
        while (i < header.length) {
            val c = header[i++]
            when {
                c == '\\' && (quoted || depth > 0) -> i++
                c == '"' && depth == 0 -> quoted = !quoted
                quoted -> Unit
                c == '(' -> depth++
                c == ')' && depth > 0 -> depth--
                depth > 0 -> Unit
                c == ';' -> out += StringBuilder()
                else -> out.last().append(if (c.isWhitespace()) ' ' else c)
            }
        }
        return out.map { it.trim().replace(Regex(" +"), " ") }
    }

    /** The SVG inside a BIMI-Indicator header. */
    fun svg(header: String): String? {
        val text = header.filterNot(Char::isWhitespace)
        if (text.isEmpty() || text.length > LARGEST) return null
        return try { String(Base64.decode(text, Base64.DEFAULT)).takeIf { "<svg" in it } } catch (_: IllegalArgumentException) { null }
    }
}
