package com.awangbrace.wiznote.domain

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class KbZipNote(
    val folderPath: String,
    val title: String,
    val noteId: String,
    val markdown: Boolean,
    val body: String
)

object KbMarkdownZip {
    fun entryPath(
        folderPath: String,
        title: String,
        noteId: String,
        markdown: Boolean,
        used: MutableSet<String>
    ): String {
        val cleanFolder = folderPath.trim().trim('/')
        val rawTitle = title.ifBlank { noteId }
            .replace(Regex("""[\\/:*?"<>|]"""), "_")
            .trim()
            .ifBlank { noteId }
        val lower = rawTitle.lowercase()
        val (base, ext) = when {
            markdown && lower.endsWith(".md") -> rawTitle.dropLast(3) to ".md"
            markdown -> rawTitle to ".md"
            lower.endsWith(".html") -> rawTitle.dropLast(5) to ".html"
            lower.endsWith(".htm") -> rawTitle.dropLast(4) to ".htm"
            else -> rawTitle to ".html"
        }
        fun join(name: String) = if (cleanFolder.isEmpty()) name else "$cleanFolder/$name"
        var path = join("$base$ext")
        if (!used.add(path)) {
            val suffix = noteId.take(6).ifBlank { "dup" }
            path = join("$base-$suffix$ext")
            var seq = 2
            while (!used.add(path)) {
                path = join("$base-$suffix-$seq$ext")
                seq += 1
            }
        }
        return path
    }

    fun write(dest: File, notes: List<KbZipNote>, manifestJson: String) {
        dest.parentFile?.mkdirs()
        ZipOutputStream(dest.outputStream()).use { zip ->
            val used = mutableSetOf<String>()
            for (note in notes) {
                val path = entryPath(note.folderPath, note.title, note.noteId, note.markdown, used)
                zip.putNextEntry(ZipEntry(path))
                zip.write(note.body.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("_manifest.json"))
            zip.write(manifestJson.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
    }
}
