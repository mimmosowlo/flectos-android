package com.flectos.domain.chat

object MessageRequestPolicy {

    data class PartitionedConversations<T>(
        val accepted: List<T>,
        val requests: List<T>,
    )

    fun isMessageRequest(
        contactPubkey: String,
        myPubkey: String?,
        savedContacts: Set<String>,
        nicknames: Map<String, String>,
        hasOwnMessage: Boolean,
        hasIncomingMessage: Boolean = true,
    ): Boolean {
        if (contactPubkey.isBlank()) return false
        if (myPubkey != null && contactPubkey == myPubkey) return false
        if (hasOwnMessage) return false
        if (!hasIncomingMessage) return false
        if (contactPubkey in savedContacts) return false
        if (!nicknames[contactPubkey].isNullOrBlank()) return false
        return true
    }

    fun <T> partitionConversations(
        conversations: List<T>,
        myPubkey: String?,
        savedContacts: Set<String>,
        nicknames: Map<String, String>,
        pubkeyOf: (T) -> String,
        hasOwnMessageOf: (T) -> Boolean,
    ): PartitionedConversations<T> {
        val accepted = ArrayList<T>()
        val requests = ArrayList<T>()
        for (conv in conversations) {
            val isReq = isMessageRequest(
                contactPubkey = pubkeyOf(conv),
                myPubkey = myPubkey,
                savedContacts = savedContacts,
                nicknames = nicknames,
                hasOwnMessage = hasOwnMessageOf(conv),
                hasIncomingMessage = true,
            )
            if (isReq) requests.add(conv) else accepted.add(conv)
        }
        return PartitionedConversations(accepted = accepted, requests = requests)
    }
}
