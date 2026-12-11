package it.farnararo.confluo.ui.contacts

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import it.farnararo.confluo.model.ChatRoomSummary
import it.farnararo.confluo.model.UnifiedContact
import it.farnararo.confluo.model.contactRoomIds
import it.farnararo.confluo.ui.theme.ConfluoPrimary

@Composable
internal fun UnlinkedContactContent(
    room: ChatRoomSummary,
    contacts: List<UnifiedContact>,
    suggestions: List<ChatRoomSummary>,
    callbacks: ContactCallbacks,
    onLoadAvatar: suspend (String) -> ByteArray?,
) {
    var newContactName by remember(room.id) { mutableStateOf(room.displayName) }
    var showExistingContacts by remember(room.id) { mutableStateOf(false) }
    val roomIds = remember(room) { room.contactRoomIds() }

    SheetHeadline("Contatto")
    OutlinedTextField(
        value = newContactName,
        onValueChange = { newContactName = it },
        label = { Text("Nome contatto") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(modifier = Modifier.height(8.dp))
    Button(
        onClick = { callbacks.onLinkRoomsToNewContact(newContactName, roomIds) },
        enabled = newContactName.isNotBlank(),
    ) {
        Text("Crea contatto")
    }
    if (suggestions.isNotEmpty()) {
        SectionTitle("Aggiungi canale")
        suggestions.forEach { suggestion ->
            SuggestedRoomRow(
                room = suggestion,
                onLink = {
                    callbacks.onLinkRoomsToNewContact(
                        nameForNewContact(newContactName, room),
                        roomIds + suggestion.id,
                    )
                },
                onLoadAvatar = onLoadAvatar,
            )
        }
    }
    if (contacts.isNotEmpty()) {
        TextButton(onClick = { showExistingContacts = !showExistingContacts }) {
            Text("Collega a contatto esistente", color = ConfluoPrimary)
        }
        if (showExistingContacts) {
            ExistingContactList(
                contacts = contacts,
                onSelectContact = { callbacks.onLinkToContact(it, roomIds) },
            )
        }
    }
}

internal fun nameForNewContact(typedName: String, room: ChatRoomSummary): String =
    typedName.ifBlank { room.displayName }
