package com.awangbrace.wiznote.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface WizDao {

    @Query("SELECT * FROM groups ORDER BY name ASC")
    fun observeGroups(): Flow<List<GroupEntity>>

    @Query("SELECT * FROM groups ORDER BY name ASC")
    suspend fun getGroups(): List<GroupEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGroups(groups: List<GroupEntity>)

    @Query("DELETE FROM groups")
    suspend fun clearGroups()

    @Query("SELECT * FROM folders ORDER BY path ASC")
    fun observeFolders(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folders WHERE kbGuid = :kbGuid OR (:includeLegacy = 1 AND kbGuid = '') ORDER BY path ASC")
    fun observeFoldersByKb(kbGuid: String, includeLegacy: Int): Flow<List<FolderEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFolders(folders: List<FolderEntity>)

    @Query("DELETE FROM folders")
    suspend fun clearFolders()

    @Query("DELETE FROM folders WHERE kbGuid = :kbGuid OR (:includeLegacy = 1 AND kbGuid = '')")
    suspend fun clearFoldersByKb(kbGuid: String, includeLegacy: Int)

    @Query("SELECT * FROM tags ORDER BY name ASC")
    fun observeTags(): Flow<List<TagEntity>>

    @Query("SELECT * FROM tags WHERE kbGuid = :kbGuid OR (:includeLegacy = 1 AND kbGuid = '') ORDER BY name ASC")
    fun observeTagsByKb(kbGuid: String, includeLegacy: Int): Flow<List<TagEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTags(tags: List<TagEntity>)

    @Query("DELETE FROM tags")
    suspend fun clearTags()

    @Query("DELETE FROM tags WHERE kbGuid = :kbGuid OR (:includeLegacy = 1 AND kbGuid = '')")
    suspend fun clearTagsByKb(kbGuid: String, includeLegacy: Int)

    @Query("SELECT * FROM notes ORDER BY isStarred DESC, modified DESC")
    fun observeAllNotes(): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE kbGuid = :kbGuid OR (:includeLegacy = 1 AND kbGuid = '') ORDER BY isStarred DESC, modified DESC")
    fun observeAllNotesByKb(kbGuid: String, includeLegacy: Int): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE isStarred = 1 ORDER BY modified DESC")
    fun observeStarredNotes(): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE isStarred = 1 AND (kbGuid = :kbGuid OR (:includeLegacy = 1 AND kbGuid = '')) ORDER BY modified DESC")
    fun observeStarredNotesByKb(kbGuid: String, includeLegacy: Int): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE category = :category OR category LIKE :category || '%' ORDER BY isStarred DESC, modified DESC")
    fun observeNotesByCategory(category: String): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE (kbGuid = :kbGuid OR (:includeLegacy = 1 AND kbGuid = '')) AND (category = :category OR category LIKE :category || '%') ORDER BY isStarred DESC, modified DESC")
    fun observeNotesByCategoryAndKb(kbGuid: String, includeLegacy: Int, category: String): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE tags LIKE '%' || :tagGuid || '%' ORDER BY isStarred DESC, modified DESC")
    fun observeNotesByTag(tagGuid: String): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE (kbGuid = :kbGuid OR (:includeLegacy = 1 AND kbGuid = '')) AND tags LIKE '%' || :tagGuid || '%' ORDER BY isStarred DESC, modified DESC")
    fun observeNotesByTagAndKb(kbGuid: String, includeLegacy: Int, tagGuid: String): Flow<List<NoteEntity>>

    @Query("UPDATE notes SET isStarred = :starred WHERE docGuid = :docGuid")
    suspend fun setNoteStarred(docGuid: String, starred: Boolean)

    @Query("SELECT * FROM notes WHERE hasPendingUpload = 1 ORDER BY modified ASC")
    suspend fun getPendingNotes(): List<NoteEntity>

    @Query("SELECT COUNT(*) FROM notes WHERE hasPendingUpload = 1")
    fun observePendingCount(): Flow<Int>

    @Query(
        """
        SELECT * FROM notes
        WHERE (kbGuid = :kbGuid OR (:includeLegacy = 1 AND kbGuid = ''))
          AND (title LIKE '%' || :query || '%'
           OR abstractText LIKE '%' || :query || '%'
           OR markdownContent LIKE '%' || :query || '%')
        ORDER BY isStarred DESC, modified DESC
        """
    )
    suspend fun searchLocalNotesByKb(kbGuid: String, includeLegacy: Int, query: String): List<NoteEntity>

    @Query(
        """
        SELECT * FROM notes
        WHERE title LIKE '%' || :query || '%'
           OR abstractText LIKE '%' || :query || '%'
           OR markdownContent LIKE '%' || :query || '%'
        ORDER BY isStarred DESC, modified DESC
        """
    )
    suspend fun searchLocalNotes(query: String): List<NoteEntity>

    @Query("SELECT * FROM notes WHERE kbGuid = :kbGuid OR (:includeLegacy = 1 AND kbGuid = '')")
    suspend fun listNotesByKb(kbGuid: String, includeLegacy: Int): List<NoteEntity>

    @Query("SELECT * FROM notes WHERE docGuid = :docGuid LIMIT 1")
    suspend fun getNoteById(docGuid: String): NoteEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNote(note: NoteEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNotes(notes: List<NoteEntity>)

    @Query("SELECT docGuid FROM notes WHERE (kbGuid = :kbGuid OR (:includeLegacy = 1 AND kbGuid = '')) AND hasPendingUpload = 0")
    suspend fun getSyncedNoteIdsByKb(kbGuid: String, includeLegacy: Int): List<String>

    @Query("DELETE FROM notes WHERE docGuid = :docGuid")
    suspend fun deleteNote(docGuid: String)

    @Query("DELETE FROM notes")
    suspend fun clearNotes()

    @Query("SELECT COUNT(*) FROM notes")
    suspend fun countNotes(): Int
}
