package it.farnararo.confluo.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import it.farnararo.confluo.model.UnifiedContact
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ContactStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val openJobs = mutableListOf<Job>()

    private val contactsFile: File by lazy { File(temporaryFolder.root, "contacts.preferences_pb") }

    private fun openDataStore(): DataStore<Preferences> {
        val job = Job()
        openJobs += job
        return PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + job),
            produceFile = { contactsFile },
        )
    }

    private fun closeOpenDataStores() = runBlocking {
        openJobs.forEach { it.cancel() }
        openJobs.forEach { it.join() }
        openJobs.clear()
    }

    @After
    fun tearDown() = closeOpenDataStores()

    private val anna = UnifiedContact("anna", "Anna", "likes tea", listOf("!wa", "!tg"))
    private val bruno = UnifiedContact("bruno", "Bruno", "", listOf("!sig"))

    private val accountA = "@alice:example.org"
    private val accountB = "@bob:example.org"

    private suspend fun ContactStore.contactsOf(userId: String?) = contactsFlow(flowOf(userId)).first()

    @Test
    fun contactsFlowIsEmptyWhenNothingWasStored() = runTest {
        val store = ContactStore(openDataStore())

        assertTrue(store.contactsOf(accountA).isEmpty())
    }

    @Test
    fun updatedContactsRoundTripThroughTheFlow() = runTest {
        val store = ContactStore(openDataStore())

        store.update(accountA) { listOf(anna, bruno) }

        assertEquals(listOf(anna, bruno), store.contactsOf(accountA))
    }

    @Test
    fun updateReceivesTheCurrentContactsAndReplacesThem() = runTest {
        val store = ContactStore(InMemoryPreferencesDataStore())
        store.update(accountA) { listOf(anna) }

        store.update(accountA) { current -> current.map { it.copy(notes = "new") } + bruno }

        assertEquals(listOf(anna.copy(notes = "new"), bruno), store.contactsOf(accountA))
    }

    @Test
    fun notesSurviveRecreatingTheStoreOnTheSameFile() = runTest {
        ContactStore(openDataStore()).update(accountA) { listOf(anna) }
        closeOpenDataStores()

        val reopened = ContactStore(openDataStore())

        assertEquals(listOf(anna), reopened.contactsOf(accountA))
        assertEquals("likes tea", reopened.contactsOf(accountA).single().notes)
    }

    @Test
    fun corruptJsonYieldsAnEmptyList() = runTest {
        val dataStore = openDataStore()
        dataStore.edit { it[ContactStore.contactsKey(accountA)] = "{not valid json" }

        assertTrue(ContactStore(dataStore).contactsOf(accountA).isEmpty())
    }

    @Test
    fun updateRecoversFromCorruptJsonUsingAnEmptyList() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        dataStore.edit { it[ContactStore.contactsKey(accountA)] = "[[[" }
        val store = ContactStore(dataStore)

        store.update(accountA) { current -> current + bruno }

        assertEquals(listOf(bruno), store.contactsOf(accountA))
    }

    @Test
    fun contactsAreEmptyWhenNoSessionIsActive() = runTest {
        val store = ContactStore(InMemoryPreferencesDataStore())
        store.update(accountA) { listOf(anna) }

        assertTrue(store.contactsOf(null).isEmpty())
    }

    @Test
    fun contactsOfOneAccountAreInvisibleToAnotherAndReturnAfterSwitchingBack() = runTest {
        val store = ContactStore(InMemoryPreferencesDataStore())
        store.update(accountA) { listOf(anna) }
        val activeUserId = MutableStateFlow<String?>(accountA)
        val contacts = store.contactsFlow(activeUserId)

        assertEquals(listOf(anna), contacts.first())

        activeUserId.value = accountB
        assertTrue(contacts.first().isEmpty())
        store.update(accountB) { listOf(bruno) }
        assertEquals(listOf(bruno), contacts.first())

        activeUserId.value = accountA
        assertEquals(listOf(anna), contacts.first())
    }
}

private class InMemoryPreferencesDataStore : DataStore<Preferences> {
    private val state = MutableStateFlow(emptyPreferences())

    override val data: Flow<Preferences> = state

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        val updated = transform(state.value)
        state.value = updated
        return updated
    }
}
