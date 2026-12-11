package it.farnararo.confluo.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactBookSuggestionsTest {
    private fun room(
        id: String,
        name: String,
        network: BridgeNetwork = BridgeNetwork.MATRIX,
        bot: Boolean = false,
    ) = testRoom(id, name, network, bot)

    private fun bookWithAnna(): ContactBook =
        ContactBook().createContact("Anna", "!wa", contactId = "anna")

    @Test
    fun suggestionsMatchTheSameNameOnOtherNetworksIgnoringCaseAndSpaces() {
        val current = room("!wa", "Anna", BridgeNetwork.WHATSAPP)
        val telegram = room("!tg", "  anna ", BridgeNetwork.TELEGRAM)
        val rooms = listOf(current, telegram, room("!other", "Bruno", BridgeNetwork.SIGNAL))

        val suggestions = ContactBook().suggestedRoomsFor(current, rooms)

        assertEquals(listOf(telegram), suggestions)
    }

    @Test
    fun suggestionsExcludeRoomsOnTheSameNetwork() {
        val current = room("!wa", "Anna", BridgeNetwork.WHATSAPP)
        val rooms = listOf(current, room("!wa2", "Anna", BridgeNetwork.WHATSAPP))

        assertTrue(ContactBook().suggestedRoomsFor(current, rooms).isEmpty())
    }

    @Test
    fun suggestionsExcludeEmailThreads() {
        val current = room("!wa", "Anna", BridgeNetwork.WHATSAPP)
        val rooms = listOf(current, room("!mail", "Anna", BridgeNetwork.EMAIL))

        assertTrue(ContactBook().suggestedRoomsFor(current, rooms).isEmpty())
    }

    @Test
    fun emailThreadsGetNoSuggestions() {
        val current = room("!mail", "Anna", BridgeNetwork.EMAIL)
        val rooms = listOf(current, room("!tg", "Anna", BridgeNetwork.TELEGRAM))

        assertTrue(ContactBook().suggestedRoomsFor(current, rooms).isEmpty())
    }

    @Test
    fun suggestionsExcludeWhatsAppStatusRooms() {
        val current = room("!tg", "Anna", BridgeNetwork.TELEGRAM)
        val status = testRoom("!status", "Anna", BridgeNetwork.WHATSAPP, whatsAppStatus = true)

        assertTrue(ContactBook().suggestedRoomsFor(current, listOf(current, status)).isEmpty())
    }

    @Test
    fun suggestionsExcludeGroupChats() {
        val current = room("!wa", "Anna", BridgeNetwork.WHATSAPP)
        val group = testRoom("!group", "Anna", BridgeNetwork.TELEGRAM, direct = false)

        assertTrue(ContactBook().suggestedRoomsFor(current, listOf(current, group)).isEmpty())
    }

    @Test
    fun suggestionsExcludeBridgeBotRooms() {
        val current = room("!wa", "Anna", BridgeNetwork.WHATSAPP)
        val rooms = listOf(current, room("!bot", "Anna", BridgeNetwork.TELEGRAM, bot = true))

        assertTrue(ContactBook().suggestedRoomsFor(current, rooms).isEmpty())
    }

    @Test
    fun suggestionsExcludeRoomsAlreadyLinkedToAContact() {
        val current = room("!wa", "Anna", BridgeNetwork.WHATSAPP)
        val linkedElsewhere = room("!tg", "Anna", BridgeNetwork.TELEGRAM)
        val book = ContactBook().createContact("Other Anna", "!tg", contactId = "other")

        assertTrue(book.suggestedRoomsFor(current, listOf(current, linkedElsewhere)).isEmpty())
    }

    @Test
    fun suggestionsExcludeRoomsAlreadyLinkedToTheSameContact() {
        val current = room("!wa", "Anna", BridgeNetwork.WHATSAPP)
        val linked = room("!tg", "Anna", BridgeNetwork.TELEGRAM)
        val book = bookWithAnna().linkRoom("anna", "!tg")

        assertTrue(book.suggestedRoomsFor(current, listOf(current, linked)).isEmpty())
    }

    @Test
    fun suggestionsAreEmptyForABlankRoomName() {
        val current = room("!wa", "   ", BridgeNetwork.WHATSAPP)
        val rooms = listOf(current, room("!tg", "", BridgeNetwork.TELEGRAM))

        assertTrue(ContactBook().suggestedRoomsFor(current, rooms).isEmpty())
    }

    @Test
    fun suggestionsForAMergedRoomExcludeItsOwnMemberRooms() {
        val whatsApp = room("!wa", "Anna", BridgeNetwork.WHATSAPP)
        val telegram = room("!tg", "Anna", BridgeNetwork.TELEGRAM)
        val signal = room("!sig", "Anna", BridgeNetwork.SIGNAL)
        val merged = testRoom("merged", "Anna", BridgeNetwork.WHATSAPP, mergedRooms = listOf(whatsApp, telegram))

        val suggestions = ContactBook().suggestedRoomsFor(merged, listOf(whatsApp, telegram, signal))

        assertEquals(listOf(signal), suggestions)
    }
}
