package it.farnararo.confluo.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import it.farnararo.confluo.model.UnifiedContact
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private val Context.contactDataStore: DataStore<Preferences> by preferencesDataStore(name = "confluo_contacts")

class ContactStore(private val dataStore: DataStore<Preferences>) {

    constructor(context: Context) : this(context.contactDataStore)

    fun contactsFlow(userIdFlow: Flow<String?>): Flow<List<UnifiedContact>> =
        combine(dataStore.data, userIdFlow) { preferences, userId ->
            if (userId == null) emptyList() else decode(preferences[contactsKey(userId)])
        }

    suspend fun update(userId: String, transform: (List<UnifiedContact>) -> List<UnifiedContact>) {
        val key = contactsKey(userId)
        dataStore.edit { preferences ->
            preferences[key] = encode(transform(decode(preferences[key])))
        }
    }

    private fun decode(raw: String?): List<UnifiedContact> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { jsonCodec.decodeFromString(contactListSerializer, raw) }
            .getOrDefault(emptyList())
    }

    private fun encode(contacts: List<UnifiedContact>): String =
        jsonCodec.encodeToString(contactListSerializer, contacts)

    internal companion object {
        fun contactsKey(userId: String) = stringPreferencesKey("unified_contacts_json:$userId")
        private val jsonCodec = Json { ignoreUnknownKeys = true }
        private val contactListSerializer = ListSerializer(UnifiedContact.serializer())
    }
}
