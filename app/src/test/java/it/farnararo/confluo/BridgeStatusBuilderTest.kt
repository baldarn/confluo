package it.farnararo.confluo

import it.farnararo.confluo.data.buildBridgeStatuses
import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.ChatRoomSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeStatusBuilderTest {

    private val readyNetworks = setOf(
        BridgeNetwork.WHATSAPP,
        BridgeNetwork.INSTAGRAM,
        BridgeNetwork.MESSENGER,
    )

    @Test
    fun instagramDefaultsToInstagrambot() {
        val statuses = buildBridgeStatuses(
            summaries = emptyList(),
            domain = "example.org",
            readyNetworks = readyNetworks,
        )

        val instagram = statuses.first { it.network == BridgeNetwork.INSTAGRAM }
        assertEquals("@instagrambot:example.org", instagram.botUserId)
        assertNull(instagram.roomId)
        assertFalse(instagram.isConnected)
    }

    @Test
    fun instagramIgnoresDeadPreDeployRoomWithUnansweredLogin() {
        val deadIgRoom = ChatRoomSummary(
            id = "!dead-ig-room:example.org",
            displayName = "Instagram bridge bot",
            lastMessage = "login",
            lastTimestampMs = 2000L,
            unreadCount = 0,
            isEncrypted = false,
            isDirect = true,
            isPinned = false,
            isLowPriority = false,
            network = BridgeNetwork.INSTAGRAM,
            avatarUrl = null,
            isBridgeBotRoom = true,
            memberUserIds = listOf("@alice:example.org", "@instagrambot:example.org"),
        )

        val statuses = buildBridgeStatuses(
            summaries = listOf(deadIgRoom),
            domain = "example.org",
            readyNetworks = readyNetworks,
        )

        val instagram = statuses.first { it.network == BridgeNetwork.INSTAGRAM }
        assertEquals("@instagrambot:example.org", instagram.botUserId)
        assertNull(instagram.roomId)
        assertFalse(instagram.isConnected)
    }

    @Test
    fun instagramUsesActiveInstagrambotRoomWhenPresent() {
        val igBotRoom = ChatRoomSummary(
            id = "!ig-room:example.org",
            displayName = "Instagram bridge bot",
            lastMessage = "Use `help` for help",
            lastTimestampMs = 2000L,
            unreadCount = 0,
            isEncrypted = false,
            isDirect = true,
            isPinned = false,
            isLowPriority = false,
            network = BridgeNetwork.INSTAGRAM,
            avatarUrl = null,
            isBridgeBotRoom = true,
            memberUserIds = listOf("@alice:example.org", "@instagrambot:example.org"),
            joinedMembersCount = 2,
        )

        val statuses = buildBridgeStatuses(
            summaries = listOf(igBotRoom),
            domain = "example.org",
            readyNetworks = readyNetworks,
        )

        val instagram = statuses.first { it.network == BridgeNetwork.INSTAGRAM }
        assertEquals("@instagrambot:example.org", instagram.botUserId)
        assertEquals("!ig-room:example.org", instagram.roomId)
        assertFalse(instagram.isConnected)
    }

    @Test
    fun instagramIgnoresOrphanBotRoomWhereBotNeverJoined() {
        val orphanRoom = ChatRoomSummary(
            id = "!orphan-ig:example.org",
            displayName = "Instagram bridge bot",
            lastMessage = "Hello",
            lastTimestampMs = 2000L,
            unreadCount = 0,
            isEncrypted = false,
            isDirect = true,
            isPinned = false,
            isLowPriority = false,
            network = BridgeNetwork.INSTAGRAM,
            avatarUrl = null,
            isBridgeBotRoom = true,
            memberUserIds = listOf("@alice:example.org", "@instagrambot:example.org"),
            joinedMembersCount = 1,
        )

        val statuses = buildBridgeStatuses(
            summaries = listOf(orphanRoom),
            domain = "example.org",
            readyNetworks = readyNetworks,
        )

        val instagram = statuses.first { it.network == BridgeNetwork.INSTAGRAM }
        assertEquals("@instagrambot:example.org", instagram.botUserId)
        assertNull(instagram.roomId)
        assertFalse(instagram.isConnected)
    }

    @Test
    fun messengerDefaultsToFacebookbot() {
        val statuses = buildBridgeStatuses(
            summaries = emptyList(),
            domain = "example.org",
            readyNetworks = readyNetworks,
        )

        val messenger = statuses.first { it.network == BridgeNetwork.MESSENGER }
        assertEquals("@facebookbot:example.org", messenger.botUserId)
        assertTrue(messenger.summary.contains("Non collegato"))
        assertFalse(messenger.isSyncing)
    }

    @Test
    fun telegramMarksSyncingWhenLoggedInWithoutChatsOrAutoJoining() {
        val tgBotRoom = ChatRoomSummary(
            id = "!tg-room:example.org",
            displayName = "Telegram bridge bot",
            lastMessage = "Successfully logged in as +39123456789",
            lastTimestampMs = 3000L,
            unreadCount = 0,
            isEncrypted = false,
            isDirect = true,
            isPinned = false,
            isLowPriority = false,
            network = BridgeNetwork.TELEGRAM,
            avatarUrl = null,
            isBridgeBotRoom = true,
            memberUserIds = listOf("@alice:example.org", "@telegrambot:example.org"),
            joinedMembersCount = 2,
        )

        val waitingStatuses = buildBridgeStatuses(
            summaries = listOf(tgBotRoom),
            domain = "example.org",
            readyNetworks = readyNetworks,
        )
        val tgWaiting = waitingStatuses.first { it.network == BridgeNetwork.TELEGRAM }
        assertTrue(tgWaiting.isConnected)
        assertTrue(tgWaiting.isSyncing)

        val autoJoinStatuses = buildBridgeStatuses(
            summaries = listOf(tgBotRoom),
            domain = "example.org",
            readyNetworks = readyNetworks,
            autoJoiningNetworks = setOf(BridgeNetwork.TELEGRAM),
        )
        val tgAutoJoining = autoJoinStatuses.first { it.network == BridgeNetwork.TELEGRAM }
        assertTrue(tgAutoJoining.isSyncing)
        assertTrue(tgAutoJoining.summary.contains("Sincronizzazione"))
    }

    @Test
    fun disconnectedNetworkOverridesOldLoginMessageDuringSync() {
        val subitoBotRoom = ChatRoomSummary(
            id = "!subito-room:example.org",
            displayName = "Subito.it bridge bot",
            lastMessage = "Successfully logged in as `me_1`.",
            lastTimestampMs = 4000L,
            unreadCount = 0,
            isEncrypted = false,
            isDirect = true,
            isPinned = false,
            isLowPriority = false,
            network = BridgeNetwork.SUBITO,
            avatarUrl = null,
            isBridgeBotRoom = true,
            memberUserIds = listOf("@alice:example.org", "@subitobot:example.org"),
            joinedMembersCount = 2,
        )

        val statuses = buildBridgeStatuses(
            summaries = listOf(subitoBotRoom),
            domain = "example.org",
            readyNetworks = readyNetworks + BridgeNetwork.SUBITO,
            disconnectedNetworks = setOf(BridgeNetwork.SUBITO),
        )
        val subito = statuses.first { it.network == BridgeNetwork.SUBITO }
        assertFalse(subito.isConnected)
        assertFalse(subito.isSyncing)
        assertTrue(subito.summary.contains("Scollegato"))
    }

    @Test
    fun italianLogoutMessageMarksBridgeDisconnected() {
        val subitoBotRoom = ChatRoomSummary(
            id = "!subito-room:example.org",
            displayName = "Subito.it bridge bot",
            lastMessage = "Sessione Subito.it scollegata.",
            lastTimestampMs = 5000L,
            unreadCount = 0,
            isEncrypted = false,
            isDirect = true,
            isPinned = false,
            isLowPriority = false,
            network = BridgeNetwork.SUBITO,
            avatarUrl = null,
            isBridgeBotRoom = true,
            memberUserIds = listOf("@alice:example.org", "@subitobot:example.org"),
            joinedMembersCount = 2,
        )

        val statuses = buildBridgeStatuses(
            summaries = listOf(subitoBotRoom),
            domain = "example.org",
            readyNetworks = readyNetworks + BridgeNetwork.SUBITO,
        )
        val subito = statuses.first { it.network == BridgeNetwork.SUBITO }
        assertFalse(subito.isConnected)
        assertFalse(subito.isSyncing)
        assertTrue(subito.summary.contains("Scollegato"))
    }

    @Test
    fun emptyAccountStopsInitialSyncSpinnerAfterGraceWindow() {
        val loginTs = 1_000_000L
        val airbnbBotRoom = ChatRoomSummary(
            id = "!airbnb-room:example.org",
            displayName = "Airbnb",
            lastMessage = "Successfully logged in as `777`.",
            lastTimestampMs = loginTs,
            unreadCount = 0,
            isEncrypted = false,
            isDirect = true,
            isPinned = false,
            isLowPriority = false,
            network = BridgeNetwork.AIRBNB,
            avatarUrl = null,
            isBridgeBotRoom = true,
            memberUserIds = listOf("@alice:example.org", "@airbnbbot:example.org"),
            joinedMembersCount = 2,
        )

        val duringWindow = buildBridgeStatuses(
            summaries = listOf(airbnbBotRoom),
            domain = "example.org",
            readyNetworks = readyNetworks + BridgeNetwork.AIRBNB,
            nowMs = loginTs + 30_000L,
        ).first { it.network == BridgeNetwork.AIRBNB }
        assertTrue(duringWindow.isConnected)
        assertTrue(duringWindow.isSyncing)

        val afterWindow = buildBridgeStatuses(
            summaries = listOf(airbnbBotRoom),
            domain = "example.org",
            readyNetworks = readyNetworks + BridgeNetwork.AIRBNB,
            nowMs = loginTs + 150_000L,
        ).first { it.network == BridgeNetwork.AIRBNB }
        assertTrue(afterWindow.isConnected)
        assertFalse(afterWindow.isSyncing)
        assertTrue(afterWindow.summary.contains("nessuna chat ancora"))
    }

    @Test
    fun emailBridgeIsActiveWhenThreadRoomsExist() {
        val emailBotRoom = ChatRoomSummary(
            id = "!email-bot:example.org",
            displayName = "Email bridge bot",
            lastMessage = "Successfully logged in as mario@gmail.com",
            lastTimestampMs = 1000L,
            unreadCount = 0,
            isEncrypted = false,
            isDirect = true,
            isPinned = false,
            isLowPriority = false,
            network = BridgeNetwork.EMAIL,
            avatarUrl = null,
            isBridgeBotRoom = true,
            memberUserIds = listOf("@alice:example.org", "@emailbot:example.org"),
            joinedMembersCount = 2,
        )
        val emailThread = emailBotRoom.copy(
            id = "!thread:example.org",
            displayName = "Fattura marzo",
            lastTimestampMs = 2000L,
            isBridgeBotRoom = false,
            memberUserIds = listOf("@alice:example.org", "@emailbot:example.org", "@email_anna_example.com:example.org"),
            joinedMembersCount = 3,
        )

        val statuses = buildBridgeStatuses(
            summaries = listOf(emailBotRoom, emailThread),
            domain = "example.org",
            readyNetworks = readyNetworks + BridgeNetwork.EMAIL,
        )
        val email = statuses.first { it.network == BridgeNetwork.EMAIL }
        assertEquals("@emailbot:example.org", email.botUserId)
        assertEquals("!email-bot:example.org", email.roomId)
        assertTrue(email.isConnected)
        assertFalse(email.isSyncing)
        assertEquals("Attivo • chat sincronizzate", email.summary)
    }

    @Test
    fun unprovisionedBridgeRequiresServerActivationWhenNotPresent() {
        val statuses = buildBridgeStatuses(
            summaries = emptyList(),
            domain = "example.org",
            readyNetworks = readyNetworks,
            provisionedNetworks = mapOf(
                BridgeNetwork.WHATSAPP to false,
                BridgeNetwork.INSTAGRAM to true,
            ),
        )

        val wa = statuses.first { it.network == BridgeNetwork.WHATSAPP }
        assertEquals(false, wa.isServerProvisioned)
        assertTrue(wa.requiresServerActivation)
        assertEquals("Non attivo sul server • attiva da desktop o server", wa.summary)

        val ig = statuses.first { it.network == BridgeNetwork.INSTAGRAM }
        assertEquals(true, ig.isServerProvisioned)
        assertFalse(ig.requiresServerActivation)

        val msg = statuses.first { it.network == BridgeNetwork.MESSENGER }
        assertNull(msg.isServerProvisioned)
        assertFalse(msg.requiresServerActivation)
    }

    @Test
    fun existingBotRoomOverridesNegativeProvisioningMap() {
        val igBotRoom = ChatRoomSummary(
            id = "!ig-room:example.org",
            displayName = "Instagram bridge bot",
            lastMessage = "Use `help` for help",
            lastTimestampMs = 2000L,
            unreadCount = 0,
            isEncrypted = false,
            isDirect = true,
            isPinned = false,
            isLowPriority = false,
            network = BridgeNetwork.INSTAGRAM,
            avatarUrl = null,
            isBridgeBotRoom = true,
            memberUserIds = listOf("@alice:example.org", "@instagrambot:example.org"),
            joinedMembersCount = 2,
        )

        val statuses = buildBridgeStatuses(
            summaries = listOf(igBotRoom),
            domain = "example.org",
            readyNetworks = readyNetworks,
            provisionedNetworks = mapOf(BridgeNetwork.INSTAGRAM to false),
        )

        val ig = statuses.first { it.network == BridgeNetwork.INSTAGRAM }
        assertEquals(true, ig.isServerProvisioned)
        assertFalse(ig.requiresServerActivation)
    }
}
