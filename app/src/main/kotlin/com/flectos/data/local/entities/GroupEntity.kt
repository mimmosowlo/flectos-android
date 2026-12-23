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
    val removed: Boolean = false,
    // La member list e' ancora quella minima di bootstrap ({invitante, noi}): il
    // gruppo e' nato da un invito e la lista dichiarata dall'invitante NON e'
    // fidata (fix F3). Si azzera al primo aggiornamento firmato dall'admin ormai
    // noto. Finche' e' true un mittente fuori lista va messo IN ATTESA e non
    // rifiutato: non sappiamo ancora chi siano i membri veri.
    @ColumnInfo(defaultValue = "0")
    val membersProvisional: Boolean = false,
    // FL-03 (audit 2026-09-21): il gruppo e' nato da un `group_invite` di uno
    // SCONOSCIUTO e non e' ancora confermato dal titolare. La lista dichiarata si
    // accetta intera (vedi GroupRosterTrustPolicy.initialMembersForInvite), ma
    // l'AUTORITA' che si attribuisce da sola no: finche' e' true nessun admin
    // dichiarato dal payload puo' riscrivere il roster. Si azzera con il tap di
    // conferma in chat (o nasce false se l'invitante e' un contatto salvato).
    // defaultValue dichiarato ANCHE qui, con la stessa ragione di `removed`: la
    // migrazione aggiunge la colonna con DEFAULT 0 (obbligatorio in SQLite per un
    // NOT NULL su tabella non vuota) e Room confronta lo schema atteso con quello
    // reale; senza l'annotazione il CREATE TABLE delle installazioni nuove non
    // avrebbe il default e i due schemi divergerebbero, impedendo l'avvio
    // (fallbackToDestructiveMigration e' disattivato di proposito).
    @ColumnInfo(defaultValue = "0")
    val unconfirmed: Boolean = false,
    // Candidato autenticato, senza autorità fino alla conferma esplicita.
    val pendingRoster: String? = null,
)
