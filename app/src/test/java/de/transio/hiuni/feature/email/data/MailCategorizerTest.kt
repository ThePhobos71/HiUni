package de.transio.hiuni.feature.email.data

import org.junit.Assert.assertEquals
import org.junit.Test

class MailCategorizerTest {

    private fun cat(address: String) = MailCategorizer.categorize(address)

    @Test
    fun `Rundmail-Verteiler der Uni`() {
        assertEquals(MailCategory.RUNDMAIL, cat("rundmail@uni-hildesheim.de"))
        assertEquals(MailCategory.RUNDMAIL, cat("RundMail-Studierende@uni-hildesheim.de"))
        assertEquals(MailCategory.RUNDMAIL, cat("newsletter@example.org"))
    }

    @Test
    fun `automatische Absender und Uni-Systeme`() {
        assertEquals(MailCategory.SYSTEM, cat("noreply@learnweb.uni-hildesheim.de"))
        assertEquals(MailCategory.SYSTEM, cat("no-reply@example.org"))
        assertEquals(MailCategory.SYSTEM, cat("lsf@uni-hildesheim.de"))
        assertEquals(MailCategory.SYSTEM, cat("moodle@learnweb.uni-hildesheim.de"))
        assertEquals(MailCategory.SYSTEM, cat("MAILER-DAEMON@uni-hildesheim.de"))
    }

    @Test
    fun `Menschen sind persoenlich`() {
        assertEquals(MailCategory.PERSONAL, cat("hesenius@uni-hildesheim.de"))
        assertEquals(MailCategory.PERSONAL, cat("pruefungsamt@uni-hildesheim.de"))
        assertEquals(MailCategory.PERSONAL, cat("max.mustermann@gmail.com"))
        assertEquals(MailCategory.PERSONAL, cat("kaputt"))
    }
}
