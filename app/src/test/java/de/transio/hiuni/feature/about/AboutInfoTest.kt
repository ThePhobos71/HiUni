package de.transio.hiuni.feature.about

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AboutInfoTest {

    @Test
    fun `QR-Matrix fuer den Release-Link ist quadratisch und eine gueltige QR-Groesse`() {
        val matrix = buildQrMatrix(HIUNI_RELEASES_URL)
        // QR-Versionen haben 21, 25, 29, ... Module pro Seite (17 + 4 * Version).
        assertTrue(matrix.size >= 21)
        assertEquals(0, (matrix.size - 17) % 4)
    }

    @Test
    fun `Finder-Muster liegt ohne Rand direkt in der Ecke`() {
        val matrix = buildQrMatrix(HIUNI_RELEASES_URL)
        // Äußerer 7x7-Ring dunkel, innerer Ring hell, Kern dunkel.
        for (i in 0 until 7) {
            assertTrue(matrix[i, 0])
            assertTrue(matrix[0, i])
            assertTrue(matrix[i, 6])
            assertTrue(matrix[6, i])
        }
        assertTrue(!matrix[1, 1])
        assertTrue(matrix[3, 3])
    }

    @Test
    fun `QR-Matrix dekodiert wieder zum Release-Link`() {
        val matrix = buildQrMatrix(HIUNI_RELEASES_URL)
        val scale = 4
        val quiet = 4
        val side = (matrix.size + 2 * quiet) * scale
        val pixels = IntArray(side * side) { 0xFFFFFFFF.toInt() }
        for (y in 0 until matrix.size) for (x in 0 until matrix.size) {
            if (!matrix[x, y]) continue
            for (dy in 0 until scale) for (dx in 0 until scale) {
                val px = (x + quiet) * scale + dx
                val py = (y + quiet) * scale + dy
                pixels[py * side + px] = 0xFF000000.toInt()
            }
        }
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, pixels)))
        assertEquals(HIUNI_RELEASES_URL, QRCodeReader().decode(bitmap).text)
    }

    @Test
    fun `Listen sind gefuellt und ohne Gedankenstriche`() {
        assertTrue(ABOUT_DATA_SOURCES.isNotEmpty())
        assertTrue(ABOUT_OSS_LIBRARIES.isNotEmpty())
        val texts = ABOUT_DATA_SOURCES.flatMap { listOf(it.title, it.detail) } +
            ABOUT_OSS_LIBRARIES.flatMap { listOf(it.name, it.license) }
        texts.forEach { assertTrue(it, '\u2014' !in it && '\u2013' !in it) }
    }

    @Test
    fun `Versionszeile enthaelt Name und Code`() {
        assertEquals("1.4.2 (10402)", formatVersionLine("1.4.2", 10402))
    }
}
