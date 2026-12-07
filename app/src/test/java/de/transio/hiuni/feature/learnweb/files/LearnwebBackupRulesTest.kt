package de.transio.hiuni.feature.learnweb.files

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `allowBackup=false` verhindert ab Android 12 die Übertragung von Gerät zu Gerät
 * nicht. Kursmaterial unter filesDir/learnweb/ muss deshalb in den
 * Data-Extraction-Regeln für beide Wege ausgeschlossen sein.
 */
class LearnwebBackupRulesTest {

    @Test
    fun `learnweb-Ordner ist für Cloud-Backup und Geräteübertragung ausgeschlossen`() {
        val file = listOf("src/main/res/xml/data_extraction_rules.xml", "app/src/main/res/xml/data_extraction_rules.xml")
            .map(::File).first { it.isFile }
        val xml = file.readText().replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
        val exclude = Regex("""<exclude\s+domain="file"\s+path="learnweb/"\s*/>""")
        for (section in listOf("cloud-backup", "device-transfer")) {
            val body = Regex("<$section>(.*?)</$section>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)
            assertTrue("$section fehlt", body != null)
            assertTrue("$section schließt learnweb/ nicht aus", exclude.containsMatchIn(body!!))
        }
    }
}
