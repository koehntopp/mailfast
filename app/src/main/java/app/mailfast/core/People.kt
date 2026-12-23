package app.mailfast.core

import org.json.JSONObject
import java.text.Normalizer

/** One address of a Fastmail contact. [hints] are other words people may look for: nicknames and the company. */
data class Contact(val address: Address, val hints: String) {
    companion object {
        /** Reads a JSContact card (RFC 9553). One entry per address, the preferred one first. */
        fun of(card: JSONObject): List<Contact> {
            fun entries(key: String) = card.optJSONObject(key)?.let { o -> o.keys().asSequence().mapNotNull(o::optJSONObject).toList() }.orEmpty()
            val organizations = entries("organizations").mapNotNull { it.str("name") }
            val nicknames = entries("nicknames").mapNotNull { it.str("name") }
            val name = card.optJSONObject("name")?.let(::fullName)?.ifBlank { null } ?: nicknames.firstOrNull() ?: organizations.firstOrNull()
            return entries("emails").sortedBy { it.optInt("pref", 101) }
                .mapNotNull { e -> e.str("address")?.trim()?.takeIf { "@" in it } }
                .map { Contact(Address(name, it), (nicknames + organizations).joinToString(" ")) }
        }

        private fun fullName(o: JSONObject): String {
            o.str("full")?.takeIf { it.isNotBlank() }?.let { return it.trim() }
            val parts = o.objects("components").filter { it.str("kind") != "separator" }
            val order = listOf("title", "given", "given2", "surname", "surname2", "credential", "generation")
            val sorted = if (o.optBoolean("isOrdered")) parts else parts.sortedBy { p -> order.indexOf(p.str("kind")).let { if (it < 0) order.size else it } }
            return sorted.mapNotNull { it.str("value") }.joinToString(" ").trim()
        }
    }
}

/** Everyone who can be suggested as a recipient, best guesses first. */
class People(contacts: List<Contact>, recent: List<Address>) {
    private class Entry(val address: Address, hints: String) {
        val text = fold("${address.name.orEmpty()} ${address.email} $hints")
        val words = text.split(separators).filter { it.isNotEmpty() }
    }

    private val entries: List<Entry>

    init {
        val saved = contacts.associateBy { it.address.email.lowercase() }
        val met = recent.map { it.email.lowercase() }
        // Contacts with recent mail, then the other contacts, then people who only turned up in mail.
        entries = met.mapNotNull(saved::get).map { Entry(it.address, it.hints) } +
            (saved - met.toSet()).values.sortedBy { fold(it.address.display) }.map { Entry(it.address, it.hints) } +
            recent.filter { it.email.lowercase() !in saved }.map { Entry(it, "") }
    }

    /** Finds people by the beginnings of any words in name, address, nickname or company. Matches inside a word come last. */
    fun find(typed: String, without: Set<String> = emptySet(), limit: Int = 5): List<Address> {
        val wanted = fold(typed).split(separators).filter { it.isNotEmpty() }
        if (wanted.isEmpty()) return emptyList()
        val open = entries.filter { it.address.email.lowercase() !in without }
        val (good, rest) = open.partition { e -> wanted.all { w -> e.words.any { it.startsWith(w) } } }
        return (good.asSequence() + rest.asSequence().filter { e -> wanted.all { it in e.text } }).take(limit).map { it.address }.toList()
    }

    companion object {
        val NONE = People(emptyList(), emptyList())
        private val separators = Regex("[^\\p{L}\\p{N}]+")
        private val marks = Regex("\\p{Mn}+")

        /** Makes "Köhler" and "kohler" the same. */
        private fun fold(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD).replace(marks, "").lowercase().replace("ß", "ss")
    }
}
