package com.awangbrace.wiznote.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Room
import androidx.room.RoomDatabase

@Entity(tableName = "folders")
data class FolderEntity(
    @PrimaryKey val path: String,
    val noteCount: Int = 0
)

@Entity(tableName = "tags")
data class TagEntity(
    @PrimaryKey val tagGuid: String,
    val name: String
)

@Entity(tableName = "notes")
data class NoteEntity(
    @PrimaryKey val docGuid: String,
    val title: String,
    val category: String,
    val abstractText: String,
    val htmlContent: String?,
    val markdownContent: String?,
    val created: Long,
    val modified: Long,
    val isMarkdown: Boolean,
    val lastSyncedAt: Long,
    val serverDataModified: Long = 0L,
    val hasPendingUpload: Boolean = false,
    val isLocalOnly: Boolean = false,
    val isStarred: Boolean = false,
    val tags: String = "",
    val attachmentCount: Int = 0
)

@Database(
    entities = [FolderEntity::class, TagEntity::class, NoteEntity::class],
    version = 3,
    exportSchema = false
)
abstract class WizDatabase : RoomDatabase() {
    abstract fun wizDao(): WizDao

    companion object {
        @Volatile
        private var instance: WizDatabase? = null

        fun getInstance(context: Context): WizDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    WizDatabase::class.java,
                    "wiznote_cache.db"
                ).fallbackToDestructiveMigration().build().also { instance = it }
            }
    }
}
