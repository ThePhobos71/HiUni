package de.transio.hiuni.core.search

import de.transio.hiuni.feature.rooms.data.Campus
import de.transio.hiuni.feature.rooms.data.LsfRoom
import de.transio.hiuni.feature.rooms.data.RoomLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomAndLecturerSearchTest {

    private val rooms = listOf(
        LsfRoom(1, "SC.B.0.37", "Seminarraum", Campus.SAMELSON),
        LsfRoom(2, "SC.B.0.3", "Seminarraum", Campus.SAMELSON),
        LsfRoom(3, "HC.E.0.Hörsaal 3", "Hörsaal", Campus.HAUPTCAMPUS),
        LsfRoom(4, "BC.L.0.57", "stud. Arbeitsraum", Campus.BUEHLER),
        LsfRoom(5, "SC.A.0.09", "Großer Seminarraum", Campus.SAMELSON)
    )

    @Test
    fun `Raumcode findet den Raum, exakter Treffer zuerst`() {
        assertEquals(listOf("SC.B.0.3", "SC.B.0.37"), RoomSearch.search(rooms, "SC.B.0.3").map { it.code })
        assertEquals(listOf("SC.B.0.37"), RoomSearch.search(rooms, "sc.b.0.37").map { it.code })
    }

    @Test
    fun `Raumcode ohne Punkte und Raumart finden ebenfalls`() {
        assertEquals(listOf("SC.B.0.37"), RoomSearch.search(rooms, "scb037").map { it.code })
        assertEquals(listOf("HC.E.0.Hörsaal 3"), RoomSearch.search(rooms, "Hörsaal").map { it.code })
        assertEquals(listOf("BC.L.0.57"), RoomSearch.search(rooms, "arbeitsraum bühler").map { it.code })
    }

    @Test
    fun `Fremdtext findet keinen Raum und die Liste ist gekappt`() {
        assertTrue(RoomSearch.search(rooms, "Klausur").isEmpty())
        assertTrue(RoomSearch.search(rooms, "   ").isEmpty())
        assertEquals(2, RoomSearch.search(rooms, "sc", limit = 2).size)
    }

    @Test
    fun `bekannte Lehrende aus Kursen, dedupliziert`() {
        val names = listOf("Prof. Dr. Erika Mustermann", "Prof. Dr. Erika Mustermann", "", "Hans Beispiel")
        assertEquals(listOf("Prof. Dr. Erika Mustermann"), LecturerSearch.known(names, "muster"))
        assertTrue(LecturerSearch.known(names, "xyz").isEmpty())
    }

    @Test
    fun `Nachname fuer die LSF-Suche`() {
        assertEquals("Mustermann", LecturerSearch.surnameOf("Prof. Dr. Erika Mustermann"))
        assertEquals("Mustermann", LecturerSearch.surnameOf("Mustermann, Erika"))
        assertEquals("Mustermann", LecturerSearch.surnameOf("Mustermann"))
    }

    @Test
    fun `LSF-Suche wird erst ab drei Zeichen und ohne Ziffern angeboten`() {
        assertEquals("Meyer", LecturerSearch.lsfQueryFor("  Meyer "))
        assertNull(LecturerSearch.lsfQueryFor("Me"))
        assertNull(LecturerSearch.lsfQueryFor("SC.B.0.37"))
    }

    @Test
    fun `Ortsangabe aus dem LSF wird zum Raum mit Campus`() {
        val ref = RoomLocation.parse("Gebäude C (Samelson-Campus) - SC.C.2.13 (Seminarraum)")!!
        assertEquals("SC.C.2.13", ref.code)
        assertEquals("Seminarraum", ref.type)
        assertEquals(Campus.SAMELSON, ref.campus)
        assertTrue(ref.inRoomFinder)
        assertFalse(RoomLocation.parse("Gebäude C (Samelson-Campus) - SC.C.1.47 (Computerraum)")!!.inRoomFinder)
        assertTrue(RoomLocation.parse("Gebäude E (Hauptcampus) - HC.E.0.Hörsaal 3")!!.inRoomFinder)
        assertNull(RoomLocation.parse(""))
        assertNull(RoomLocation.parse("Online")!!.campus)
    }
}
