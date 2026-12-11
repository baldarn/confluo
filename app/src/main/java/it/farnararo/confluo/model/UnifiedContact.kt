package it.farnararo.confluo.model

import kotlinx.serialization.Serializable

@Serializable
data class UnifiedContact(
    val id: String,
    val displayName: String,
    val notes: String = "",
    val roomIds: List<String> = emptyList(),
)
