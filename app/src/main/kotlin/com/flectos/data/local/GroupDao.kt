package com.flectos.data.local

import androidx.room.*
import com.flectos.data.local.entities.GroupEntity
import com.flectos.data.local.entities.GroupKeyEntity
import com.flectos.data.local.entities.GroupMemberEntity
import kotlinx.coroutines.flow.Flow

data class GroupMemberCount(val groupId: String, val count: Int)

@Dao
interface GroupDao {

    @Query("SELECT * FROM groups ORDER BY lastMessageAt DESC")
    fun getAllGroups(): Flow<List<GroupEntity>>

    @Query("SELECT * FROM groups WHERE groupId = :groupId")
    suspend fun getGroupById(groupId: String): GroupEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGroup(group: GroupEntity)

    /** Non riscrive ruolo/roster/contatori cambiati mentre l'admin attende il signer. */
    @Query("""
        UPDATE groups SET name = :name, picture = :picture
        WHERE groupId = :groupId AND groupType = 'large' AND myRole = 'admin'
          AND unconfirmed = 0 AND removed = 0
          AND name = :previousName AND picture IS :previousPicture
          AND (SELECT MAX(keyVersion) FROM group_keys WHERE groupId = :groupId) = :keyVersion
    """)
    suspend fun updatePreparedLargeGroupMetadata(
        groupId: String, name: String, picture: String?, previousName: String,
        previousPicture: String?, keyVersion: Int,
    ): Int

    @Query("DELETE FROM groups WHERE groupId = :groupId")
    suspend fun deleteGroup(groupId: String)

    // --- Membri ---

    @Query("SELECT * FROM group_members WHERE groupId = :groupId")
    suspend fun getMembersForGroup(groupId: String): List<GroupMemberEntity>

    @Query("SELECT groupId, COUNT(*) AS count FROM group_members GROUP BY groupId")
    fun observeMemberCounts(): Flow<List<GroupMemberCount>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMember(member: GroupMemberEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMembers(members: List<GroupMemberEntity>)

    @Query("DELETE FROM group_members WHERE groupId = :groupId AND pubkey = :pubkey")
    suspend fun removeMember(groupId: String, pubkey: String)

    @Query("DELETE FROM group_members WHERE groupId = :groupId")
    suspend fun removeAllMembers(groupId: String)

    /**
     * Sostituisce l'intera lista membri di un gruppo, atomicamente.
     *
     * `removeAllMembers` + `upsertMembers` come due chiamate separate lasciano
     * una finestra in cui il gruppo non ha NESSUN membro: un crash o una kill
     * del processo lì in mezzo svuota la lista, e da quel momento ogni messaggio
     * del gruppo viene messo in attesa perché il mittente non risulta membro.
     * In una sola transazione quella finestra non esiste.
     */
    @Transaction
    suspend fun replaceMembers(groupId: String, members: List<GroupMemberEntity>) {
        removeAllMembers(groupId)
        upsertMembers(members)
    }

    /** Consenso, metadata e roster cambiano insieme anche in caso di crash. */
    @Transaction
    suspend fun applyRoster(group: GroupEntity, members: List<GroupMemberEntity>) {
        val current = getGroupById(group.groupId) ?: return
        replaceMembers(group.groupId, members)
        // Il contatore messaggi può essere avanzato durante la validazione.
        // Il roster non deve sovrascrivere stato non correlato con uno snapshot.
        upsertGroup(current.copy(name = group.name, picture = group.picture,
            myRole = group.myRole, unconfirmed = group.unconfirmed, removed = group.removed,
            membersProvisional = group.membersProvisional, pendingRoster = group.pendingRoster))
    }

    @Query("UPDATE groups SET pendingRoster = :candidate WHERE groupId = :groupId")
    suspend fun setPendingRoster(groupId: String, candidate: String?)

    @Query("UPDATE groups SET unconfirmed = 0, pendingRoster = NULL WHERE groupId = :groupId")
    suspend fun confirmRoster(groupId: String)

    // --- Chiavi di gruppo ---

    @Query("SELECT * FROM group_keys WHERE groupId = :groupId ORDER BY keyVersion DESC LIMIT 1")
    suspend fun getCurrentGroupKey(groupId: String): GroupKeyEntity?

    // Tutte le versioni di chiave (più recente prima): dopo una rotazione i
    // messaggi vecchi sono cifrati con una versione precedente, servono per
    // decifrare lo storico.
    @Query("SELECT * FROM group_keys WHERE groupId = :groupId ORDER BY keyVersion DESC")
    suspend fun getAllGroupKeys(groupId: String): List<GroupKeyEntity>

    @Query("SELECT * FROM group_keys WHERE groupId = :groupId AND keyVersion = :keyVersion LIMIT 1")
    suspend fun getGroupKey(groupId: String, keyVersion: Int): GroupKeyEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGroupKey(key: GroupKeyEntity)

    // --- Contatori ---

    @Query("UPDATE groups SET lastMessageAt = :ts WHERE groupId = :groupId")
    suspend fun updateLastMessageAt(groupId: String, ts: Long)

    @Query("UPDATE groups SET unreadCount = unreadCount + 1 WHERE groupId = :groupId")
    suspend fun incrementUnread(groupId: String)

    @Query("UPDATE groups SET unreadCount = 0 WHERE groupId = :groupId")
    suspend fun clearUnread(groupId: String)

    @Query("UPDATE groups SET removed = :removed WHERE groupId = :groupId")
    suspend fun setRemoved(groupId: String, removed: Boolean)

    @Query("UPDATE groups SET membersProvisional = :provisional WHERE groupId = :groupId")
    suspend fun setMembersProvisional(groupId: String, provisional: Boolean)

    // FL-03: conferma (o annulla) il gruppo nato da un invito di uno sconosciuto.
    // Da qui gli admin della lista acquistano autorita' sul roster: e' l'unico
    // effetto del tap "Conferma" in chat.
    @Query("UPDATE groups SET unconfirmed = :unconfirmed WHERE groupId = :groupId")
    suspend fun setUnconfirmed(groupId: String, unconfirmed: Boolean)

    // --- Wipe totale (logout) ---
    // Il logout deve azzerare TUTTE le tabelle di gruppo: il DB SQLCipher non viene
    // cancellato al logout, quindi senza questo wipe groups/membri/chiavi della
    // vecchia identità sopravvivono e comparirebbero nella sidebar della nuova. I
    // dati si ricostruiscono dai relay al re-login (gift wrap kind:1059/1060).

    // --- Backup: dump e restore wholesale ---

    @Query("SELECT * FROM groups")
    suspend fun getAllGroupsForBackup(): List<GroupEntity>

    @Query("SELECT * FROM group_members")
    suspend fun getAllMembersForBackup(): List<GroupMemberEntity>

    @Query("SELECT * FROM group_keys")
    suspend fun getAllKeysForBackup(): List<GroupKeyEntity>

    // Restore = MERGE, il locale vince: IGNORE (non REPLACE). Sovrascrivere una
    // chiave di gruppo locale valida con una piu' vecchia dello snapshot potrebbe
    // impedire la decifratura del gruppo. Stessa scelta per gruppi/membri: uno
    // stato locale piu' recente non va declassato da un backup vecchio.
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertGroupsBackup(rows: List<GroupEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMembersBackup(rows: List<GroupMemberEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertKeysBackup(rows: List<GroupKeyEntity>)

    @Query("DELETE FROM groups")
    suspend fun clearAllGroups()

    @Query("DELETE FROM group_members")
    suspend fun clearAllMembers()

    @Query("DELETE FROM group_keys")
    suspend fun clearAllKeys()

    /** Azzera membri, chiavi e gruppi in un'unica transazione (atomica). */
    @Transaction
    suspend fun clearAll() {
        clearAllKeys()
        clearAllMembers()
        clearAllGroups()
    }
}
