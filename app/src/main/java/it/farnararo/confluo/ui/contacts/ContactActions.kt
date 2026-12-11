package it.farnararo.confluo.ui.contacts

import it.farnararo.confluo.data.ContactStore
import it.farnararo.confluo.model.ContactBook
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class ContactActions(
    private val store: ContactStore,
    private val scope: CoroutineScope,
    private val currentUserId: StateFlow<String?>,
) {
    fun linkRoomsToNewContact(name: String, roomIds: List<String>) =
        edit { book -> book.createContactWithRooms(name, roomIds) }

    fun linkRoomsToContact(contactId: String, roomIds: List<String>) =
        edit { it.linkRooms(contactId, roomIds) }

    fun unlinkRoom(roomId: String) =
        edit { it.unlinkRoom(roomId) }

    fun setContactNotes(contactId: String, notes: String) =
        edit { it.setNotes(contactId, notes) }

    fun renameContact(contactId: String, name: String) =
        edit { it.renameContact(contactId, name) }

    fun callbacks() = ContactCallbacks(
        onLinkRoomsToNewContact = ::linkRoomsToNewContact,
        onLinkToContact = ::linkRoomsToContact,
        onUnlinkRoom = ::unlinkRoom,
        onRenameContact = ::renameContact,
        onSetNotes = ::setContactNotes,
    )

    private fun edit(change: (ContactBook) -> ContactBook) {
        val userId = currentUserId.value ?: return
        scope.launch {
            store.update(userId) { change(ContactBook(it)).contacts }
        }
    }
}
