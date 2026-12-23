package com.flectos.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import com.flectos.data.local.entities.BlockedUserEntity
import com.flectos.data.local.entities.CallRecordEntity
import com.flectos.data.local.entities.ContactEntity
import com.flectos.data.local.entities.DeletedMessageEntity
import com.flectos.data.local.entities.DraftEntity
import com.flectos.data.local.entities.EphemeralTimerEntity
import com.flectos.data.local.entities.HiddenMessageEntity
import com.flectos.data.local.entities.PendingGroupInviteEntity
import com.flectos.data.local.entities.PinnedMessageEntity
import com.flectos.data.local.entities.SavedContactEntity
import com.flectos.data.local.entities.GroupEntity
import com.flectos.data.local.entities.GroupKeyEntity
import com.flectos.data.local.entities.GroupMemberEntity
import com.flectos.data.local.entities.MessageEntity
import com.flectos.data.local.entities.OutboxEntity
import com.flectos.data.local.entities.ProfileEntity

@Database(
    entities = [
        MessageEntity::class,
        ContactEntity::class,
        ProfileEntity::class,
        GroupEntity::class,
        GroupMemberEntity::class,
        GroupKeyEntity::class,
        BlockedUserEntity::class,
        DeletedMessageEntity::class,
        EphemeralTimerEntity::class,
        SavedContactEntity::class,
        HiddenMessageEntity::class,
        PendingGroupInviteEntity::class,
        OutboxEntity::class,
        CallRecordEntity::class,
        PinnedMessageEntity::class,
        DraftEntity::class,
    ],
    version = 26,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun messageDao(): MessageDao
    abstract fun outboxDao(): OutboxDao
    abstract fun callHistoryDao(): CallHistoryDao
    abstract fun contactDao(): ContactDao
    abstract fun profileDao(): ProfileDao
    abstract fun groupDao(): GroupDao
    abstract fun blockedDao(): BlockedDao
    abstract fun deletedMessageDao(): DeletedMessageDao
    abstract fun ephemeralTimerDao(): EphemeralTimerDao
    abstract fun savedContactDao(): SavedContactDao
    abstract fun hiddenMessageDao(): HiddenMessageDao
    abstract fun pendingGroupInviteDao(): PendingGroupInviteDao
    abstract fun pinnedMessageDao(): PinnedMessageDao
    abstract fun draftDao(): DraftDao
}
