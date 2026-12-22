package com.awangbrace.wiznote

import com.awangbrace.wiznote.data.local.FolderEntity
import com.awangbrace.wiznote.ui.home.buildFolderTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderTreeTest {

    @Test
    fun buildsMultiLevelHierarchyWithRecursiveCounts() {
        val flat = listOf(
            FolderEntity("/gpu/", 0),
            FolderEntity("/gpu/bigpu/", 2),
            FolderEntity("/gpu/ci/", 2),
            FolderEntity("/gpu/ci/test case维护/", 5),
            FolderEntity("/gpu/ci/测试记录/", 2),
            FolderEntity("/My Notes/", 1)
        )
        val tree = buildFolderTree(flat)
        assertEquals(2, tree.size)

        val gpu = tree.first { it.name == "gpu" }
        assertEquals(0, gpu.depth)
        assertEquals(11, gpu.totalNoteCount)
        assertTrue(gpu.hasChildren)

        val ci = gpu.children.first { it.name == "ci" }
        assertEquals(1, ci.depth)
        assertEquals(9, ci.totalNoteCount)
        assertEquals(2, ci.children.size)
        assertEquals(2, ci.children[0].depth)
    }
}
