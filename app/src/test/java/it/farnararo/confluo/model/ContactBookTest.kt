package it.farnararo.confluo.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactBookTest {
    private fun bookWithAnna(): ContactBook =
        ContactBook().createContact("Anna", "!wa", contactId = "anna")

    @Test
    fun createContactTrimsTheNameAndLinksTheRoom() {
        val book = ContactBook().createContact("  Anna  ", "!wa", contactId = "anna")

        assertEquals(listOf(UnifiedContact("anna", "Anna", "", listOf("!wa"))), book.contacts)
        assertEquals("anna", book.contactForRoom("!wa")?.id)
    }

    @Test
    fun createContactIgnoresBlankNameOrBlankRoom() {
        val empty = ContactBook()

        assertSame(empty, empty.createContact("   ", "!wa"))
        assertSame(empty, empty.createContact("Anna", " "))
    }

    @Test
    fun linkRoomAddsTheRoomToTheContact() {
        val book = bookWithAnna().linkRoom("anna", "!tg")

        assertEquals(listOf("!wa", "!tg"), book.contactById("anna")?.roomIds)
    }

    @Test
    fun linkRoomIgnoresUnknownContactAndKeepsExistingLinks() {
        val book = bookWithAnna()

        assertSame(book, book.linkRoom("missing", "!wa"))
        assertEquals("anna", book.linkRoom("missing", "!wa").contactForRoom("!wa")?.id)
    }

    @Test
    fun linkRoomMovesTheRoomFromThePreviousContact() {
        val book = bookWithAnna()
            .linkRoom("anna", "!tg")
            .createContact("Bruno", "!sig", contactId = "bruno")
            .linkRoom("bruno", "!tg")

        assertEquals(listOf("!wa"), book.contactById("anna")?.roomIds)
        assertEquals(listOf("!sig", "!tg"), book.contactById("bruno")?.roomIds)
    }

    @Test
    fun linkRoomDeletesThePreviousContactWhenItBecomesEmpty() {
        val book = bookWithAnna()
            .createContact("Bruno", "!sig", contactId = "bruno")
            .linkRoom("bruno", "!wa")

        assertNull(book.contactById("anna"))
        assertEquals(listOf("!sig", "!wa"), book.contactById("bruno")?.roomIds)
    }

    @Test
    fun createContactMovesTheRoomOutOfItsPreviousContact() {
        val book = bookWithAnna()
            .linkRoom("anna", "!tg")
            .createContact("Bruno", "!tg", contactId = "bruno")

        assertEquals(listOf("!wa"), book.contactById("anna")?.roomIds)
        assertEquals(listOf("!tg"), book.contactById("bruno")?.roomIds)
    }

    @Test
    fun unlinkRoomKeepsTheContactWhileItHasOtherRooms() {
        val book = bookWithAnna().linkRoom("anna", "!tg").unlinkRoom("!wa")

        assertEquals(listOf("!tg"), book.contactById("anna")?.roomIds)
        assertNull(book.contactForRoom("!wa"))
    }

    @Test
    fun unlinkRoomDeletesTheContactWhenItsLastRoomIsUnlinked() {
        val book = bookWithAnna().unlinkRoom("!wa")

        assertTrue(book.contacts.isEmpty())
    }

    @Test
    fun unlinkRoomOfAnUnlinkedRoomChangesNothing() {
        val book = bookWithAnna()

        assertEquals(book, book.unlinkRoom("!unknown"))
    }

    @Test
    fun renameContactTrimsAndIgnoresBlankNames() {
        val book = bookWithAnna()

        assertEquals("Anna B", book.renameContact("anna", " Anna B ").contactById("anna")?.displayName)
        assertSame(book, book.renameContact("anna", "  "))
    }

    @Test
    fun setNotesStoresTheTextVerbatimAndKeepsRooms() {
        val book = bookWithAnna().setNotes("anna", "  likes tea\n")

        assertEquals("  likes tea\n", book.contactById("anna")?.notes)
        assertEquals(listOf("!wa"), book.contactById("anna")?.roomIds)
    }

    @Test
    fun setNotesIgnoresUnknownContacts() {
        val book = bookWithAnna().setNotes("missing", "x")

        assertEquals("", book.contactById("anna")?.notes)
    }

    @Test
    fun createContactWithRoomsLinksAllRoomsToOneContact() {
        val book = ContactBook().createContactWithRooms("Anna", listOf("!wa", "!tg"), contactId = "anna")

        assertEquals(listOf("!wa", "!tg"), book.contactById("anna")?.roomIds)
    }

    @Test
    fun createContactWithRoomsIgnoresEmptyRoomList() {
        val empty = ContactBook()

        assertSame(empty, empty.createContactWithRooms("Anna", emptyList()))
    }

    @Test
    fun linkRoomsLinksEveryRoomToTheContact() {
        val book = bookWithAnna().linkRooms("anna", listOf("!tg", "!sig"))

        assertEquals(listOf("!wa", "!tg", "!sig"), book.contactById("anna")?.roomIds)
    }

    @Test
    fun mergedRoomResolvesTheContactLinkedToAnyOfItsMemberRooms() {
        val merged = testRoom("merged", mergedRooms = listOf(testRoom("!tg"), testRoom("!wa")))

        assertEquals("anna", bookWithAnna().contactFor(merged)?.id)
    }

    @Test
    fun mergedRoomHasNoContactWhenNoMemberRoomIsLinked() {
        val merged = testRoom("merged", mergedRooms = listOf(testRoom("!tg"), testRoom("!sig")))

        assertNull(bookWithAnna().contactFor(merged))
    }

    @Test
    fun singleRoomResolvesItsOwnContact() {
        assertEquals("anna", bookWithAnna().contactFor(testRoom("!wa"))?.id)
    }

    @Test
    fun contactRoomIdsOfAMergedRoomAreItsMemberRoomIds() {
        val merged = testRoom("merged", mergedRooms = listOf(testRoom("!tg"), testRoom("!wa")))

        assertEquals(listOf("!tg", "!wa"), merged.contactRoomIds())
        assertEquals(listOf("!wa"), testRoom("!wa").contactRoomIds())
    }
}
