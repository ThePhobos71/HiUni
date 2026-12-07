package de.transio.hiuni.feature.learnweb.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LearnwebFileTypesTest {

    @Test
    fun `Typ aus Dateiendung`() {
        assertEquals("pdf", LearnwebFileTypes.typeKeyForName("Blatt 1.PDF"))
        assertEquals("document", LearnwebFileTypes.typeKeyForName("a.docx"))
        assertEquals("spreadsheet", LearnwebFileTypes.typeKeyForName("a.xlsx"))
        assertEquals("powerpoint", LearnwebFileTypes.typeKeyForName("a.pptx"))
        assertEquals("archive", LearnwebFileTypes.typeKeyForName("a.zip"))
        assertNull(LearnwebFileTypes.typeKeyForName("ohne Endung"))
    }

    @Test
    fun `Anzeige-Label je Typ, unbekannt ergibt Datei`() {
        assertEquals("PDF", LearnwebFileTypes.label("pdf", null))
        assertEquals("Word", LearnwebFileTypes.label("document", null))
        assertEquals("PowerPoint", LearnwebFileTypes.label("powerpoint", null))
        assertEquals("Datei", LearnwebFileTypes.label(null, null))
        // Nach dem Laden gewinnt die echte Endung.
        assertEquals("GMS", LearnwebFileTypes.label("unknown", "modell.gms"))
        assertEquals("PDF", LearnwebFileTypes.label(null, "x.pdf"))
    }

    @Test
    fun `MIME-Typ fürs Öffnen`() {
        assertEquals("application/pdf", LearnwebFileTypes.mimeFor("x.pdf", null))
        assertEquals("application/pdf", LearnwebFileTypes.mimeFor("x", "application/pdf; charset=binary"))
        assertEquals(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            LearnwebFileTypes.mimeFor("x.docx", "application/octet-stream")
        )
        assertEquals("*/*", LearnwebFileTypes.mimeFor("x.unbekannt", null))
    }

    @Test
    fun `Endung aus MIME, wenn der Name keine hat`() {
        assertEquals("pdf", LearnwebFileTypes.extensionForMime("application/pdf"))
        assertNull(LearnwebFileTypes.extensionForMime("application/octet-stream"))
    }

    @Test
    fun `sicherer Dateiname`() {
        assertEquals("Blatt 01 (Lösung).pdf", LearnwebFileTypes.safeFileName("Blatt 01 (Lösung).pdf"))
        assertEquals("a_b_c.pdf", LearnwebFileTypes.safeFileName("a/b\\c.pdf"))
        assertEquals("datei", LearnwebFileTypes.safeFileName("  ..  "))
    }

    @Test
    fun `Größe lesbar`() {
        assertEquals("512 B", LearnwebFileTypes.formatSize(512))
        assertEquals("1,5 KB", LearnwebFileTypes.formatSize(1536))
        assertEquals("2,3 MB", LearnwebFileTypes.formatSize(2_400_000))
        // Kein "1003,4 KB": ab 1000 Einheiten springt die Anzeige weiter.
        assertEquals("1,0 MB", LearnwebFileTypes.formatSize(1_027_500))
        assertEquals("1,1 GB", LearnwebFileTypes.formatSize(1_200_000_000))
    }
}
