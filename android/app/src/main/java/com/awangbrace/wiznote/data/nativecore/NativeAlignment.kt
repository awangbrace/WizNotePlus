package com.awangbrace.wiznote.data.nativecore

/**
 * Path and id rules shared by the native-core bridge and the HTTP fallback.
 * Kept free of Android APIs so unit tests can lock the PC/Android contract.
 */
object NativeAlignment {
    fun toAndroidCategory(corePath: String): String {
        val trimmed = corePath.trim()
        if (trimmed.isEmpty() || trimmed == "/") return "/"
        val withLeading = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
        return if (withLeading.endsWith("/")) withLeading else "$withLeading/"
    }

    fun stripTrailingSlashForCore(androidCategory: String): String {
        val trimmed = androidCategory.trim()
        if (trimmed.isEmpty() || trimmed == "/") return "/"
        val withLeading = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
        val stripped = withLeading.trimEnd('/')
        return stripped.ifEmpty { "/" }
    }

    fun toCoreFolderPath(parent: String, child: String): String {
        val cleanParent = stripTrailingSlashForCore(parent)
        val cleanChild = child.trim().trim('/')
        return if (cleanParent == "/") "/$cleanChild" else "$cleanParent/$cleanChild"
    }

    fun renamedFolderCorePath(oldCategory: String, newName: String): String {
        val oldCore = stripTrailingSlashForCore(oldCategory)
        val trimmed = oldCore.trim('/')
        val parent = trimmed.substringBeforeLast('/', "")
        val child = newName.trim().trim('/')
        return if (parent.isBlank()) "/$child" else "/$parent/$child"
    }

    fun canDeleteFolder(category: String): Boolean =
        stripTrailingSlashForCore(category) != "/"

    /** Same suffix the shared core uses in `convert_legacy_note_to_md_copy`. */
    fun markdownCopyTitle(title: String): String {
        val base = title.trim().ifBlank { "未命名" }
        return if (base.contains("（Markdown 副本）")) base else "$base（Markdown 副本）"
    }

    fun shouldOfferLegacyConvert(isMarkdown: Boolean): Boolean = !isMarkdown

    /**
     * Revision download id. Numeric `version` matches the Wiz HTTP path.
     * A non-numeric core `revId` is used only when version is absent.
     */
    fun revisionLookupId(version: Long, revId: String?): String? {
        if (version > 0L) return version.toString()
        val extra = revId?.trim().orEmpty()
        return extra.ifEmpty { null }
    }
}
