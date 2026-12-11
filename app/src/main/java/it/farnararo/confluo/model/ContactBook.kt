package it.farnararo.confluo.model

import java.util.UUID

data class ContactBook(val contacts: List<UnifiedContact> = emptyList()) {

    fun contactById(contactId: String): UnifiedContact? =
        contacts.firstOrNull { it.id == contactId }

    fun contactForRoom(roomId: String): UnifiedContact? =
        contacts.firstOrNull { roomId in it.roomIds }

    fun contactFor(room: ChatRoomSummary): UnifiedContact? =
        contactForRoom(room.id) ?: room.mergedRooms.firstNotNullOfOrNull { contactForRoom(it.id) }

    fun createContact(
        name: String,
        roomId: String,
        contactId: String = UUID.randomUUID().toString(),
    ): ContactBook {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty() || roomId.isBlank()) return this
        val created = UnifiedContact(id = contactId, displayName = trimmedName, roomIds = listOf(roomId))
        return ContactBook(unlinked(roomId) + created)
    }

    fun createContactWithRooms(
        name: String,
        roomIds: List<String>,
        contactId: String = UUID.randomUUID().toString(),
    ): ContactBook {
        val firstRoomId = roomIds.firstOrNull() ?: return this
        return createContact(name, firstRoomId, contactId).linkRooms(contactId, roomIds.drop(1))
    }

    fun linkRooms(contactId: String, roomIds: List<String>): ContactBook =
        roomIds.fold(this) { book, roomId -> book.linkRoom(contactId, roomId) }

    fun linkRoom(contactId: String, roomId: String): ContactBook {
        if (roomId.isBlank() || contactById(contactId) == null) return this
        val updated = contacts.map { contact ->
            val remainingRooms = contact.roomIds - roomId
            val rooms = if (contact.id == contactId) remainingRooms + roomId else remainingRooms
            contact.copy(roomIds = rooms)
        }
        return ContactBook(updated.filter { it.roomIds.isNotEmpty() })
    }

    fun unlinkRoom(roomId: String): ContactBook = ContactBook(unlinked(roomId))

    fun renameContact(contactId: String, name: String): ContactBook {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) return this
        return updateContact(contactId) { it.copy(displayName = trimmedName) }
    }

    fun setNotes(contactId: String, notes: String): ContactBook =
        updateContact(contactId) { it.copy(notes = notes) }

    fun suggestedRoomsFor(room: ChatRoomSummary, allRooms: List<ChatRoomSummary>): List<ChatRoomSummary> {
        val wantedName = normalizeName(room.displayName)
        if (wantedName.isEmpty() || room.network == BridgeNetwork.EMAIL) return emptyList()
        val ownRoomIds = room.contactRoomIds()
        return allRooms.filter { candidate ->
            candidate.id !in ownRoomIds &&
                candidate.network != room.network &&
                isSuggestableCandidate(candidate) &&
                normalizeName(candidate.displayName) == wantedName &&
                contactForRoom(candidate.id) == null
        }
    }

    private fun unlinked(roomId: String): List<UnifiedContact> =
        contacts
            .map { it.copy(roomIds = it.roomIds - roomId) }
            .filter { it.roomIds.isNotEmpty() }

    private fun updateContact(contactId: String, transform: (UnifiedContact) -> UnifiedContact): ContactBook =
        ContactBook(contacts.map { if (it.id == contactId) transform(it) else it })

    private fun normalizeName(name: String): String = name.trim().lowercase()

    private fun isSuggestableCandidate(candidate: ChatRoomSummary): Boolean =
        candidate.isConversation && candidate.isDirect && candidate.network != BridgeNetwork.EMAIL
}

internal fun ChatRoomSummary.contactRoomIds(): List<String> =
    if (isMerged) mergedRooms.map { it.id } else listOf(id)
