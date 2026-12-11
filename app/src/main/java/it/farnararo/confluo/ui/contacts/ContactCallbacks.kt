package it.farnararo.confluo.ui.contacts

data class ContactCallbacks(
    val onLinkRoomsToNewContact: (name: String, roomIds: List<String>) -> Unit = { _, _ -> },
    val onLinkToContact: (contactId: String, roomIds: List<String>) -> Unit = { _, _ -> },
    val onUnlinkRoom: (roomId: String) -> Unit = {},
    val onRenameContact: (contactId: String, name: String) -> Unit = { _, _ -> },
    val onSetNotes: (contactId: String, notes: String) -> Unit = { _, _ -> },
)
