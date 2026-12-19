package de.transio.hiuni.feature.email.data

import de.transio.hiuni.feature.email.data.folders.ServerFolderInfo
import jakarta.mail.Folder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Serverfreie Abbildung eines LIST-Eintrags auf [ServerFolderInfo].
 */
class ImapFolderMappingTest {

    private val messagesAndFolders = Folder.HOLDS_MESSAGES or Folder.HOLDS_FOLDERS

    @Test
    fun `Attribute werden klein geschrieben, normaler Ordner ist waehlbar`() {
        val info = ImapClient.toServerFolderInfo(
            fullName = "INBOX.Trash",
            separator = '.',
            attributes = arrayOf("\\HasNoChildren", "\\Trash"),
            type = messagesAndFolders,
        )
        assertEquals("INBOX.Trash", info.path)
        assertEquals('.', info.delimiter)
        assertEquals(setOf("\\hasnochildren", "\\trash"), info.attributes)
        assertTrue(info.selectable)
    }

    @Test
    fun `Noselect macht den Ordner nicht waehlbar`() {
        val info = ImapClient.toServerFolderInfo(
            fullName = "Archiv",
            separator = '/',
            attributes = arrayOf("\\Noselect", "\\HasChildren"),
            type = messagesAndFolders,
        )
        assertFalse(info.selectable)
        assertEquals(setOf("\\noselect", "\\haschildren"), info.attributes)
    }

    @Test
    fun `Ordner ohne HOLDS_MESSAGES ist nicht waehlbar`() {
        val info = ImapClient.toServerFolderInfo(
            fullName = "Projekte",
            separator = '/',
            attributes = null,
            type = Folder.HOLDS_FOLDERS,
        )
        assertFalse(info.selectable)
        assertEquals(emptySet<String>(), info.attributes)
    }

    @Test
    fun `NIL-Trenner wird zu null`() {
        val info = ImapClient.toServerFolderInfo(
            fullName = "INBOX",
            separator = '\u0000',
            attributes = arrayOf(),
            type = Folder.HOLDS_MESSAGES,
        )
        assertNull(info.delimiter)
        assertTrue(info.selectable)
    }
}
