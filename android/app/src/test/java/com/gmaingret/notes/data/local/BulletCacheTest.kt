package com.gmaingret.notes.data.local

import com.gmaingret.notes.domain.model.Bullet
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BulletCacheTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun bullet(id: String, content: String = id) = Bullet(
        id = id, documentId = "doc-1", parentId = null, content = content,
        position = 1.0, isComplete = false, isCollapsed = false, note = null
    )

    @Test
    fun `write then read returns the bullets, without optimistic placeholders`() = runTest {
        val cache = BulletCache(tmp.newFolder())
        cache.write("doc-1", listOf(bullet("a", "milk"), bullet("temp-123"), bullet("b", "crème")))

        val read = cache.read("doc-1")!!
        assertEquals(listOf("a", "b"), read.map { it.id })
        assertEquals("crème", read[1].content)
    }

    @Test
    fun `unknown document reads as null, and clear removes everything`() = runTest {
        val cache = BulletCache(tmp.newFolder())
        assertNull(cache.read("nope"))
        cache.write("doc-1", listOf(bullet("a")))
        cache.clear()
        assertNull(cache.read("doc-1"))
    }

    @Test
    fun `a corrupt file reads as null instead of crashing`() = runTest {
        val dir = tmp.newFolder()
        val cache = BulletCache(dir)
        cache.write("doc-1", listOf(bullet("a")))
        dir.listFiles()!!.single { it.name.endsWith(".json") }.writeText("{not json")
        assertNull(cache.read("doc-1"))
    }
}
