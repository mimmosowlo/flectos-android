package com.flectos.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import com.flectos.data.local.entities.ContactEntity
import com.flectos.data.local.entities.MessageEntity
import com.flectos.data.local.entities.ProfileEntity

@Database(
    entities = [MessageEntity::class, ContactEntity::class, ProfileEntity::class],
    version = 5,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun messageDao(): MessageDao
    abstract fun contactDao(): ContactDao
    abstract fun profileDao(): ProfileDao
}
