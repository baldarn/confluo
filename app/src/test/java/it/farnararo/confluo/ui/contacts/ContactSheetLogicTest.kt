package it.farnararo.confluo.ui.contacts

import it.farnararo.confluo.model.testRoom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactSheetLogicTest {
    @Test
    fun blankTypedNameFallsBackToTheRoomName() {
        assertEquals("Anna", nameForNewContact("   ", testRoom("!wa", "Anna")))
    }

    @Test
    fun typedNameWinsOverTheRoomName() {
        assertEquals("Anna B.", nameForNewContact("Anna B.", testRoom("!wa", "Anna")))
    }

    @Test
    fun noRoomIsCurrentWhenTheSheetIsOpenedFromTheInbox() {
        assertTrue(openRoomIds(null).isEmpty())
    }

    @Test
    fun theOpenChatIsCurrent() {
        assertEquals(setOf("!wa"), openRoomIds(testRoom("!wa")))
    }

    @Test
    fun everyMemberOfAnOpenMergedChatIsCurrent() {
        val merged = testRoom("merged", mergedRooms = listOf(testRoom("!wa"), testRoom("!tg")))

        assertEquals(setOf("!wa", "!tg"), openRoomIds(merged))
    }
}
