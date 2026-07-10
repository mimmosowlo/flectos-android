package com.flectos.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import com.flectos.data.local.entities.BlockedUserEntity
import com.flectos.data.local.entities.ContactEntity
import com.flectos.data.local.entities.DeletedMessageEntity
import com.flectos.data.local.entities.GroupEntity
import com.flectos.data.local.entities.GroupKeyEntity
import com.flectos.data.local.entities.GroupMemberEntity
import com.flectos.data.local.entities.MessageEntity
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
    ],
    version = 10,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun messageDao(): MessageDao
    abstract fun contactDao(): ContactDao
    abstract fun profileDao(): ProfileDao
    abstract fun groupDao(): GroupDao
    abstract fun blockedDao(): BlockedDao
    abstract fun deletedMessageDao(): DeletedMessageDao
}
