package com.flectos.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import com.flectos.data.local.entities.ContactEntity
import com.flectos.data.local.entities.MessageEntity

@Database(
    entities = [MessageEntity::class, ContactEntity::class],
    version = 2,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun messageDao(): MessageDao
    abstract fun contactDao(): ContactDao
}
