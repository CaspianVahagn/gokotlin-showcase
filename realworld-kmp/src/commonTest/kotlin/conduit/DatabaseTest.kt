package conduit

import conduit.sqlite.Database
import conduit.sqlite.DatabaseException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DatabaseTest {
    @Test
    fun transactions() = runBlocking {
        val db = Database.open("")
        db.executeScript(Embedded.SCHEMA)
        val user = db.transaction { createUser("ann", "a@b", "pw\u0000é😀") }
        assertEquals("pw\u0000é😀", db.transaction { getUserById(user.id) }?.password)
        assertNull(user.bio)

        db.transaction { createArticle("s", "t", "d", "b", user.id) }
        val e = assertFailsWith<DatabaseException> { db.transaction { getOrCreateTag("lost"); createArticle("s", "t", "d", "b", user.id) } }
        assertEquals("constraint failed: UNIQUE constraint failed: articles.slug (2067)", e.message)
        assertEquals(emptyList(), db.transaction { getAllTags() })
        assertEquals("constraint failed: FOREIGN KEY constraint failed (787)",
            assertFailsWith<DatabaseException> { db.transaction { createFollow(user.id, 99) } }.message)
        assertEquals("sql: no rows in result set", assertFailsWith<DatabaseException> { db.transaction { updateUser(99, null, null, null, null, null) } }.message)
        assertNotNull(db.transaction { getArticleBySlug("s") })
        db.close()
    }

    @Test
    fun openErrors() {
        assertEquals("unable to open database file: out of memory (14)", assertFailsWith<DatabaseException> { Database.open("/nowhere/x.db") }.message)
    }
}
