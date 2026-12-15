package de.transio.hiuni.feature.email.data

import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Properties

/**
 * Charset-Behandlung von Mail-Text: windows-1252-Bytes, die als iso-8859-1
 * deklariert sind (typisch für Rundmails), müssen € und Halbgeviertstrich ergeben.
 */
class MailTextDecoderTest {

    // "für 1€ (90ct) 10:00 – 16:00" in windows-1252: ü=0xFC, €=0x80, Strich=0x96
    private val cp1252Bytes = byteArrayOf(
        0x66, 0xFC.toByte(), 0x72, 0x20, 0x31, 0x80.toByte(), 0x20, 0x28, 0x39, 0x30, 0x63, 0x74, 0x29, 0x20,
        0x31, 0x30, 0x3A, 0x30, 0x30, 0x20, 0x96.toByte(), 0x20, 0x31, 0x36, 0x3A, 0x30, 0x30,
    )
    private val expected = "für 1€ (90ct) 10:00 – 16:00"

    @Test
    fun `iso-8859-1 deklariert wird als windows-1252 gelesen`() {
        assertEquals(expected, MailTextDecoder.decode(cp1252Bytes, "iso-8859-1"))
        assertEquals(expected, MailTextDecoder.decode(cp1252Bytes, "\"ISO-8859-1\""))
        assertEquals(expected, MailTextDecoder.decode(cp1252Bytes, "latin1"))
    }

    @Test
    fun `us-ascii oder fehlender Charset fällt auf windows-1252 zurück`() {
        assertEquals(expected, MailTextDecoder.decode(cp1252Bytes, "us-ascii"))
        assertEquals(expected, MailTextDecoder.decode(cp1252Bytes, null))
    }

    @Test
    fun `UTF-8 bleibt UTF-8, auch ohne deklarierten Charset`() {
        val utf8 = expected.toByteArray(Charsets.UTF_8)
        assertEquals(expected, MailTextDecoder.decode(utf8, "utf-8"))
        assertEquals(expected, MailTextDecoder.decode(utf8, null))
    }

    @Test
    fun `HTML ohne Header-Charset nutzt meta charset`() {
        val html = "<html><head><meta charset=\"utf-8\"></head><body>$expected</body></html>"
        val decoded = MailTextDecoder.decode(html.toByteArray(Charsets.UTF_8), null, isHtml = true)
        assertTrue(decoded.contains(expected))
    }

    @Test
    fun `quoted-printable Mail mit iso-8859-1 liefert Euro und Strich`() {
        val raw = (
            "From: rundmail@uni-hildesheim.de\r\n" +
                "Subject: Test\r\n" +
                "MIME-Version: 1.0\r\n" +
                "Content-Type: multipart/alternative; boundary=\"b\"\r\n\r\n" +
                "--b\r\n" +
                "Content-Type: text/plain; charset=\"iso-8859-1\"\r\n" +
                "Content-Transfer-Encoding: quoted-printable\r\n\r\n" +
                "f=FCr 1=80 (90ct) 10:00 =96 16:00\r\n" +
                "--b\r\n" +
                "Content-Type: text/html; charset=\"iso-8859-1\"\r\n" +
                "Content-Transfer-Encoding: quoted-printable\r\n\r\n" +
                "<p>f=FCr 1=80 (90ct) 10:00 =96 16:00</p>\r\n" +
                "--b--\r\n"
            ).toByteArray(Charsets.US_ASCII)
        val msg = MimeMessage(Session.getInstance(Properties()), raw.inputStream())
        val mp = msg.content as jakarta.mail.Multipart

        // Ursache: Angus' eigener Pfad (part.content) liefert C1-Steuerzeichen.
        assertTrue((mp.getBodyPart(0).content as String).contains('\u0080'))

        assertEquals(expected, MailTextDecoder.decodePart(mp.getBodyPart(0)).trim())
        assertEquals("<p>$expected</p>", MailTextDecoder.decodePart(mp.getBodyPart(1)).trim())
    }

    @Test
    fun `repairC1 repariert gecachte Bodies und lässt saubere Texte unverändert`() {
        val broken = String(cp1252Bytes, Charsets.ISO_8859_1)
        assertEquals(expected, MailTextDecoder.repairC1(broken))
        assertSame(expected, MailTextDecoder.repairC1(expected))
        assertEquals(null, MailTextDecoder.repairC1(null))
    }
}
