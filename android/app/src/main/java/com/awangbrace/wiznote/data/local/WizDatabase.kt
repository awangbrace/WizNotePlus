package com.awangbrace.wiznote.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity(tableName = "groups")
data class GroupEntity(
    @PrimaryKey val kbGuid: String,
    val name: String,
    val kbServer: String = "",
    val bizName: String = "",
    val note: String = "",
    val userGroup: Int = 1000,
    val isOwner: Boolean = false,
    val isEncrypted: Boolean = false
) {
    val isReadOnly: Boolean get() = !isOwner && userGroup >= 1000
}

@Entity(tableName = "folders", primaryKeys = ["kbGuid", "path"])
data class FolderEntity(
    val path: String,
    val noteCount: Int = 0,
    val kbGuid: String = ""
)

@Entity(tableName = "tags", primaryKeys = ["kbGuid", "tagGuid"])
data class TagEntity(
    val tagGuid: String,
    val name: String,
    val kbGuid: String = ""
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
    val attachmentCount: Int = 0,
    val kbGuid: String = ""
)

@Database(
    entities = [GroupEntity::class, FolderEntity::class, TagEntity::class, NoteEntity::class],
    version = 4,
    exportSchema = false
)
abstract class WizDatabase : RoomDatabase() {
    abstract fun wizDao(): WizDao

    companion object {
        @Volatile
        private var instance: WizDatabase? = null

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `groups` (
                        `kbGuid` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `kbServer` TEXT NOT NULL,
                        `bizName` TEXT NOT NULL,
                        `note` TEXT NOT NULL,
                        `userGroup` INTEGER NOT NULL,
                        `isOwner` INTEGER NOT NULL,
                        `isEncrypted` INTEGER NOT NULL,
                        PRIMARY KEY(`kbGuid`)
                    )
                    """.trimIndent()
                )
                db.execSQL("ALTER TABLE `notes` ADD COLUMN `kbGuid` TEXT NOT NULL DEFAULT ''")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `folders_new` (
                        `path` TEXT NOT NULL,
                        `noteCount` INTEGER NOT NULL,
                        `kbGuid` TEXT NOT NULL,
                        PRIMARY KEY(`kbGuid`, `path`)
                    )
                    """.trimIndent()
                )
                db.execSQL("INSERT INTO `folders_new` (`path`, `noteCount`, `kbGuid`) SELECT `path`, `noteCount`, '' FROM `folders`")
                db.execSQL("DROP TABLE `folders`")
                db.execSQL("ALTER TABLE `folders_new` RENAME TO `folders`")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `tags_new` (
                        `tagGuid` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `kbGuid` TEXT NOT NULL,
                        PRIMARY KEY(`kbGuid`, `tagGuid`)
                    )
                    """.trimIndent()
                )
                db.execSQL("INSERT INTO `tags_new` (`tagGuid`, `name`, `kbGuid`) SELECT `tagGuid`, `name`, '' FROM `tags`")
                db.execSQL("DROP TABLE `tags`")
                db.execSQL("ALTER TABLE `tags_new` RENAME TO `tags`")
            }
        }

        fun getInstance(context: Context): WizDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    WizDatabase::class.java,
                    "wiznote_cache.db"
                )
                    .addMigrations(MIGRATION_3_4)
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { instance = it }
            }
    }
}
