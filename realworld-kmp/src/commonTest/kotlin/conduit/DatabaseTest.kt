package conduit

import conduit.sqlite.Database
import conduit.sqlite.DatabaseException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

@OptIn(ExperimentalAtomicApi::class)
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

    @Test
    fun severalConnections() = runBlocking {
        val db = Database.open("build/connections-${Random.nextLong().toULong()}.db", "4") // a new file, the schema can be created only once
        db.executeScript(Embedded.SCHEMA)
        val id = db.transaction { createUser("ann", "a@b", "pw") }.id

        // four transactions are open at the same time: each waits in its thread until all have begun
        val open = AtomicInt(0)
        val names = List(4) {
            async(ioDispatcher) {
                db.transaction {
                    open.incrementAndFetch()
                    val start = TimeSource.Monotonic.markNow()
                    while (open.load() < 4 && start.elapsedNow() < 10.seconds) { /* wait */ }
                    getUserById(id)?.username.takeIf { open.load() == 4 }
                }
            }
        }.awaitAll()
        assertEquals(List(4) { "ann" }, names)

        // more callers than connections, and a failed transaction gives its connection back
        List(200) { i ->
            async(ioDispatcher) {
                if (i % 3 == 0) assertFailsWith<IllegalStateException> { db.transaction { error("no") } }
                else assertEquals("ann", db.transaction { getUserById(id) }?.username)
            }
        }.awaitAll()
        db.close()
    }

    @Test
    fun connectionsVariable() {
        assertEquals("REALWORLD_CONNECTIONS is not a number of connections: x", assertFailsWith<IllegalArgumentException> { Database.open("", "x") }.message)
        assertEquals("REALWORLD_CONNECTIONS is not a number of connections: 0", assertFailsWith<IllegalArgumentException> { Database.open("", "0") }.message)
        assertEquals("REALWORLD_CONNECTIONS=2 needs a database file", assertFailsWith<IllegalArgumentException> { Database.open("", "2") }.message)
        Database.open("", "1").close()
    }
}
