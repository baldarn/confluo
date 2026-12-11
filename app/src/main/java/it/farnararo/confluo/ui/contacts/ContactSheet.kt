package it.farnararo.confluo.ui.contacts

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.farnararo.confluo.model.ChatRoomSummary
import it.farnararo.confluo.model.ContactBook
import it.farnararo.confluo.model.UnifiedContact
import it.farnararo.confluo.model.contactRoomIds
import it.farnararo.confluo.ui.theme.ConfluoSurface
import it.farnararo.confluo.ui.theme.ConfluoTextPrimary
import it.farnararo.confluo.ui.theme.ConfluoTextSecondary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactSheet(
    room: ChatRoomSummary,
    currentRoom: ChatRoomSummary?,
    allRooms: List<ChatRoomSummary>,
    contacts: List<UnifiedContact>,
    callbacks: ContactCallbacks,
    onOpenLinkedRoom: (roomId: String) -> Unit,
    onLoadAvatar: suspend (String) -> ByteArray?,
    onDismiss: () -> Unit,
) {
    val book = remember(contacts) { ContactBook(contacts) }
    val contact = book.contactFor(room)
    val suggestions = remember(book, room, allRooms) { book.suggestedRoomsFor(room, allRooms) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = ConfluoSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            if (contact == null) {
                UnlinkedContactContent(
                    room = room,
                    contacts = contacts,
                    suggestions = suggestions,
                    callbacks = callbacks,
                    onLoadAvatar = onLoadAvatar,
                )
            } else {
                LinkedContactContent(
                    contact = contact,
                    currentRoomIds = openRoomIds(currentRoom),
                    allRooms = allRooms,
                    suggestions = suggestions,
                    callbacks = callbacks,
                    onOpenLinkedRoom = { roomId ->
                        onDismiss()
                        onOpenLinkedRoom(roomId)
                    },
                    onLoadAvatar = onLoadAvatar,
                )
            }
            Spacer(modifier = Modifier.height(32.dp))
        }
    }
}

@Composable
private fun LinkedContactContent(
    contact: UnifiedContact,
    currentRoomIds: Set<String>,
    allRooms: List<ChatRoomSummary>,
    suggestions: List<ChatRoomSummary>,
    callbacks: ContactCallbacks,
    onOpenLinkedRoom: (roomId: String) -> Unit,
    onLoadAvatar: suspend (String) -> ByteArray?,
) {
    val roomsById = remember(allRooms) { allRooms.associateBy { it.id } }
    AutoSavedTextField(
        fieldKey = "name-${contact.id}",
        savedValue = contact.displayName,
        label = "Nome contatto",
        singleLine = true,
        onSave = { callbacks.onRenameContact(contact.id, it) },
    )
    SectionTitle("Canali collegati")
    contact.roomIds.forEach { linkedRoomId ->
        val linkedRoom = roomsById[linkedRoomId]
        if (linkedRoom == null) {
            UnavailableRoomRow(onUnlink = { callbacks.onUnlinkRoom(linkedRoomId) })
            return@forEach
        }
        LinkedRoomRow(
            room = linkedRoom,
            isCurrent = linkedRoomId in currentRoomIds,
            onClick = { onOpenLinkedRoom(linkedRoomId) },
            onUnlink = { callbacks.onUnlinkRoom(linkedRoomId) },
            onLoadAvatar = onLoadAvatar,
        )
    }
    if (suggestions.isNotEmpty()) {
        SectionTitle("Aggiungi canale")
        suggestions.forEach { suggestion ->
            SuggestedRoomRow(
                room = suggestion,
                onLink = { callbacks.onLinkToContact(contact.id, listOf(suggestion.id)) },
                onLoadAvatar = onLoadAvatar,
            )
        }
    }
    SectionTitle("Note private")
    AutoSavedTextField(
        fieldKey = "notes-${contact.id}",
        savedValue = contact.notes,
        label = "Note visibili solo a te",
        singleLine = false,
        minLines = 4,
        onSave = { callbacks.onSetNotes(contact.id, it) },
    )
}

internal fun openRoomIds(currentRoom: ChatRoomSummary?): Set<String> =
    currentRoom?.contactRoomIds()?.toSet().orEmpty()

@Composable
internal fun SectionTitle(text: String) {
    Text(
        text = text,
        color = ConfluoTextSecondary,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 20.dp, bottom = 8.dp),
    )
}

@Composable
internal fun SheetHeadline(text: String) {
    Text(
        text = text,
        color = ConfluoTextPrimary,
        fontSize = 18.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(bottom = 12.dp),
    )
}
