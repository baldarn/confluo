package it.farnararo.confluo.ui.contacts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.farnararo.confluo.model.ChatRoomSummary
import it.farnararo.confluo.model.UnifiedContact
import it.farnararo.confluo.ui.theme.ConfluoPrimary
import it.farnararo.confluo.ui.theme.ConfluoSurface
import it.farnararo.confluo.ui.theme.ConfluoTextPrimary
import it.farnararo.confluo.ui.theme.ConfluoTextSecondary

@Composable
fun LinkContactDialog(
    room: ChatRoomSummary,
    contacts: List<UnifiedContact>,
    onCreateContact: (name: String) -> Unit,
    onSelectContact: (contactId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var newContactName by remember { mutableStateOf(room.displayName) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ConfluoSurface,
        title = {
            Text(
                text = "Collega a contatto",
                color = ConfluoTextPrimary,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column {
                OutlinedTextField(
                    value = newContactName,
                    onValueChange = { newContactName = it },
                    label = { Text("Nuovo contatto") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (contacts.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "Oppure scegli un contatto esistente",
                        color = ConfluoTextSecondary,
                        fontSize = 13.sp,
                    )
                    ExistingContactList(contacts = contacts, onSelectContact = onSelectContact)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onCreateContact(newContactName) },
                enabled = newContactName.isNotBlank(),
            ) {
                Text("Crea e collega", color = ConfluoPrimary)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Annulla", color = ConfluoTextSecondary)
            }
        },
    )
}

@Composable
internal fun ExistingContactList(
    contacts: List<UnifiedContact>,
    onSelectContact: (contactId: String) -> Unit,
) {
    LazyColumn(modifier = Modifier.heightIn(max = 220.dp)) {
        items(contacts, key = { it.id }) { contact ->
            Text(
                text = contact.displayName,
                color = ConfluoTextPrimary,
                fontSize = 15.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectContact(contact.id) }
                    .padding(vertical = 12.dp),
            )
        }
    }
}
