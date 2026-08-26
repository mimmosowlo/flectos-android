package com.flectos.data.local.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "groups",
    indices = [Index("lastMessageAt")]
)
data class GroupEntity(
    @PrimaryKey val groupId: String,
    val name: String,
    val picture: String?,
    val groupType: String,       // "small" | "large"
    val access: String,          // "closed" | "open"
    val myRole: String,          // "admin" | "member"
    val createdAt: Long,
    val lastMessageAt: Long = 0,
    val unreadCount: Int = 0,
    // L'admin ci ha rimossi dal gruppo (payload group_removed). Lo storico resta
    // leggibile - sono anche messaggi nostri - ma l'invio e' bloccato. Senza questo
    // flag il rimosso continuava a scrivere nel vuoto: il messaggio partiva e gli
    // altri lo scartavano in silenzio, senza alcun errore visibile.
    // defaultValue dichiarato ANCHE qui: la migrazione aggiunge la colonna con
    // DEFAULT 0 (obbligatorio in SQLite per un NOT NULL su tabella non vuota), e
    // Room confronta lo schema atteso con quello reale. Senza l'annotazione il
    // CREATE TABLE delle installazioni NUOVE non avrebbe il default e i due schemi
    // divergerebbero. fallbackToDestructiveMigration e' disattivato di proposito,
    // quindi una divergenza non cancella i dati: impedisce l'avvio.
    @ColumnInfo(defaultValue = "0")
    val removed: Boolean = false
)
