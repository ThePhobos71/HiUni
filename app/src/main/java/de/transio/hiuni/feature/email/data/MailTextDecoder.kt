package de.transio.hiuni.feature.email.data

import jakarta.mail.Part
import jakarta.mail.internet.ContentType
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Dekodiert text/plain- und text/html-Teile selbst, statt `part.content` zu nutzen.
 *
 * Hintergrund: Angus Mail dekodiert `charset=iso-8859-1` streng als Latin-1. Viele
 * Absender (Outlook, Rundmail-Verteiler) deklarieren aber Latin-1 und schicken in
 * Wahrheit windows-1252. Dort sind 0x80 (€) und 0x96 (Halbgeviertstrich) belegt,
 * in Latin-1 dagegen unsichtbare C1-Steuerzeichen (U+0080 bis U+009F), die auf dem
 * Gerät als Kästchen erscheinen. Fehlt der Charset ganz, nimmt Angus us-ascii, und
 * alle Bytes über 0x7F werden zu U+FFFD.
 *
 * Wie der WHATWG-Encoding-Standard (und damit jeder Browser) behandeln wir daher
 * iso-8859-1, latin1 und us-ascii als windows-1252. Fehlt der Charset oder ist er
 * unbekannt, wird zuerst striktes UTF-8 versucht, sonst windows-1252.
 */
internal object MailTextDecoder {

    private val WINDOWS_1252: Charset = Charset.forName("windows-1252")

    /** Labels, die laut WHATWG auf windows-1252 abgebildet werden (Auswahl der gängigen). */
    private val LATIN1_LABELS = setOf(
        "iso-8859-1", "iso8859-1", "iso_8859-1", "iso88591", "iso_8859-1:1987", "iso-ir-100",
        "latin1", "l1", "csisolatin1", "cp819", "ibm819", "8859_1", "iso8859_1",
        "windows-1252", "cp1252", "x-cp1252",
    )
    private val ASCII_LABELS = setOf(
        "us-ascii", "ascii", "us", "ansi_x3.4-1968", "iso646-us", "csascii", "iso-ir-6",
    )

    private val META_CHARSET = Regex("""<meta[^>]+charset\s*=\s*["']?\s*([A-Za-z0-9._:\-]+)""", RegexOption.IGNORE_CASE)

    /** Liest den bereits transfer-dekodierten Inhalt (QP/Base64) und wendet den Charset an. */
    fun decodePart(part: Part): String {
        val bytes = part.inputStream.use { it.readBytes() }
        val declared = runCatching {
            part.contentType?.let { ContentType(it).getParameter("charset") }
        }.getOrNull()
        val isHtml = runCatching { part.isMimeType("text/html") }.getOrDefault(false)
        return decode(bytes, declared, isHtml)
    }

    fun decode(bytes: ByteArray, declaredCharset: String?, isHtml: Boolean = false): String {
        val label = declaredCharset?.trim()?.trim('"', '\'')?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: if (isHtml) sniffHtmlMetaCharset(bytes) else null
        return when {
            label == null -> utf8OrCp1252(bytes)
            label in LATIN1_LABELS -> String(bytes, WINDOWS_1252)
            // us-ascii darf eigentlich keine Bytes > 0x7F enthalten; tut es das doch,
            // ist UTF-8 oder windows-1252 die beste Schätzung.
            label in ASCII_LABELS -> utf8OrCp1252(bytes)
            else -> {
                val cs = runCatching { Charset.forName(label) }.getOrNull()
                if (cs == null) utf8OrCp1252(bytes) else String(bytes, cs)
            }
        }
    }

    /**
     * Repariert bereits falsch dekodierten Text (z. B. in Room gecachte Bodies):
     * C1-Steuerzeichen U+0080 bis U+009F kommen in echtem Text praktisch nie vor und
     * entstehen genau dann, wenn windows-1252 als Latin-1 gelesen wurde. Die Bytes
     * werden 1:1 nach windows-1252 zurückübersetzt. Text ohne solche Zeichen bleibt
     * unverändert (gleiche Instanz).
     */
    fun repairC1(text: String?): String? {
        if (text == null || text.none { it in '\u0080'..'\u009F' }) return text
        val sb = StringBuilder(text.length)
        for (c in text) {
            if (c in '\u0080'..'\u009F') {
                val mapped = String(byteArrayOf(c.code.toByte()), WINDOWS_1252)
                // Undefinierte cp1252-Bytes (0x81, 0x8D, 0x8F, 0x90, 0x9D) bleiben wie sie sind.
                sb.append(if (mapped == "�") c.toString() else mapped)
            } else {
                sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun utf8OrCp1252(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        String(bytes, WINDOWS_1252)
    }

    private fun sniffHtmlMetaCharset(bytes: ByteArray): String? {
        val head = String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1)
        return META_CHARSET.find(head)?.groupValues?.get(1)?.lowercase()
    }
}
