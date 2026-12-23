package com.flectos.domain.model

import com.google.gson.annotations.SerializedName

data class NostrEvent(
    val id: String,
    val pubkey: String,
    @SerializedName("created_at") val createdAt: Long,
    val kind: Int,
    val tags: List<List<String>>,
    val content: String,
    val sig: String
)
