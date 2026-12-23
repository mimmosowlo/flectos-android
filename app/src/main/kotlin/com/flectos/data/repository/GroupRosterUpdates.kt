package com.flectos.data.repository

import com.flectos.data.local.GroupDao
import com.flectos.data.local.entities.GroupEntity
import com.flectos.data.local.entities.GroupMemberEntity
import com.flectos.domain.groups.RosterMember
import com.flectos.domain.groups.RosterUpdateVerdict
import com.flectos.domain.groups.canApplyRosterUpdate
import com.flectos.domain.groups.groupReplaceableKey
import com.google.gson.GsonBuilder
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

internal interface RosterTimeline {
    suspend fun lastApplied(key: String): Long?
    suspend fun markApplied(key: String, createdAt: Long)
}

/**
 * Ricezione e consenso del roster Tipo A. La stessa sezione critica protegge
 * aggiornamenti e conferma: un candidato non può essere perso né acquistare
 * autorità mentre il consenso è ancora in corso. Il candidato vive in SQLCipher,
 * nella riga del gruppo, e sopravvive a processo chiuso e riavvio.
 */
@Singleton
class GroupRosterUpdates internal constructor(
    private val dao: GroupDao,
    private val timeline: RosterTimeline,
) {
    @Inject constructor(dao: GroupDao, sync: ReplaceableSyncStore) : this(dao, object : RosterTimeline {
        override suspend fun lastApplied(key: String) = sync.lastApplied(key)
        override suspend fun markApplied(key: String, createdAt: Long) = sync.markApplied(key, createdAt)
    })

    private val mutex = Mutex()
    private val gson = GsonBuilder().disableHtmlEscaping().serializeNulls().create()

    private data class Candidate(
        @SerializedName("senderPubkey") val sender: String,
        @SerializedName("members") val members: List<Map<String, String>>,
        @SerializedName("name") val name: String?,
        @SerializedName("picture") val picture: String?,
        @SerializedName("createdAt") val createdAt: Long,
        @SerializedName("versioned") val versioned: Boolean,
        @SerializedName("removed") val removed: Boolean = false,
        @SerializedName("pictureDeclared") val pictureDeclared: Boolean = false,
    )

    suspend fun receive(
        groupId: String,
        members: List<RosterMember>,
        sender: String,
        name: String?,
        picture: String?,
        createdAt: Long,
        versioned: Boolean,
        myPubkey: String,
        removed: Boolean = false,
    ): Boolean = mutex.withLock {
        val group = dao.getGroupById(groupId) ?: return@withLock false
        if (group.groupType != "small" || group.removed) return@withLock false
        val candidate = Candidate(sender, members.map { mapOf("pubkey" to it.pubkey, "role" to it.role) },
            name, picture?.takeIf { it.startsWith("https://") }, createdAt, versioned, removed, pictureDeclared = true)
        if (!eligible(group, candidate)) return@withLock false
        if (group.unconfirmed) {
            val previous = decode(group.pendingRoster)
            // Una sola posizione non autorevole per gruppo. Un candidato non può
            // nominare gli admin autorizzati a inviare il candidato successivo.
            if (previous == null || createdAt > previous.createdAt) {
                dao.setPendingRoster(group.groupId, gson.toJson(candidate))
            }
            false
        } else {
            apply(group, candidate, myPubkey)
            true
        }
    }

    suspend fun confirm(groupId: String, myPubkey: String): Boolean = mutex.withLock {
        val group = dao.getGroupById(groupId) ?: return@withLock false
        if (group.groupType != "small" || group.removed || !group.unconfirmed) return@withLock false
        val candidate = decode(group.pendingRoster)
        if (candidate != null && eligible(group, candidate)) {
            apply(group.copy(unconfirmed = false), candidate, myPubkey)
        } else {
            dao.confirmRoster(group.groupId)
        }
        true
    }

    private suspend fun eligible(group: GroupEntity, candidate: Candidate): Boolean {
        val local = dao.getMembersForGroup(group.groupId).map { RosterMember(it.pubkey, it.role) }
        return canApplyRosterUpdate(candidate.sender, local, groupConfirmed = true,
            incomingCreatedAt = candidate.createdAt,
            lastAppliedCreatedAt = timeline.lastApplied(groupReplaceableKey(group.groupId, 39101)),
            payloadDeclaresVersion = candidate.versioned) == RosterUpdateVerdict.Apply
    }

    private suspend fun apply(group: GroupEntity, candidate: Candidate, myPubkey: String) {
        val now = System.currentTimeMillis() / 1000
        val members = candidate.members.filterNot { candidate.removed && it["pubkey"] == myPubkey }.map {
            GroupMemberEntity(group.groupId, it.getValue("pubkey"), it.getValue("role"), now)
        }
        dao.applyRoster(group.copy(
            removed = candidate.removed || members.none { it.pubkey == myPubkey },
            name = candidate.name?.takeIf { it.isNotBlank() } ?: group.name,
            picture = if (candidate.pictureDeclared) candidate.picture else group.picture,
            myRole = members.firstOrNull { it.pubkey == myPubkey }?.role ?: group.myRole,
            membersProvisional = false,
            pendingRoster = null,
        ), members)
        timeline.markApplied(groupReplaceableKey(group.groupId, 39101), candidate.createdAt)
    }

    private fun decode(json: String?): Candidate? = runCatching {
        if (json == null) return@runCatching null
        val candidate = gson.fromJson(json, Candidate::class.java)
        require(candidate.sender.matches(Regex("^[0-9a-fA-F]{64}$")))
        require(candidate.members.isNotEmpty())
        require(candidate.members.all {
            it["pubkey"]?.matches(Regex("^[0-9a-f]{64}$")) == true && it["role"] in setOf("admin", "member")
        })
        candidate
    }.getOrNull()
}
