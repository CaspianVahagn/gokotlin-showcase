package natsgokt.subject

import go.testing.T
import gokotlin.testing.*
import kotlin.test.*

private class Case(val subject: String, val valid: Boolean, val literal: Boolean)

@Test
fun validation(t: T) {
    val cases = listOf(
        Case("foo", true, true), Case("foo.bar", true, true), Case("foo.*", true, false), Case("foo.>", true, false),
        Case(">", true, false), Case("*", true, false), Case("*.bar.*", true, false), Case("fo*o", true, true), Case("foo>", true, true),
        Case("", false, false), Case("foo..bar", false, false), Case(".foo", false, false), Case("foo.", false, false),
        Case("foo.>.bar", false, false), Case(">.foo", false, false), Case("_INBOX.abc.1", true, true),
    )
    for (c in cases) {
        t.subtest(c.subject.ifEmpty { "empty" }) { _ ->
            assertEquals(c.valid, c.subject.encodeToByteArray().isValidSubject(), "valid")
            assertEquals(c.literal, c.subject.encodeToByteArray().isValidLiteralSubject(), "literal")
        }
    }
}

@Test
fun emptyTokens() {
    for (s in listOf("", "a..b", ".a", "a.")) assertTrue(s.encodeToByteArray().hasEmptyToken(), s)
    for (s in listOf("a", "a.b", "*", "a.>")) assertFalse(s.encodeToByteArray().hasEmptyToken(), s)
}

@Test
fun filterMatching() {
    val yes = listOf("foo" to "foo", "foo.*" to "foo.bar", "foo.>" to "foo.bar.baz", ">" to "a", "*.b.*" to "a.b.c", "foo.*" to "foo.*")
    val no = listOf("foo" to "foo.bar", "foo.*" to "foo", "foo.*" to "foo.bar.baz", "foo.>" to "foo", "*.b" to "a.c", "foo" to "fo")
    for ((f, l) in yes) assertTrue(Subject(f).matches(l), "$f ~ $l")
    for ((f, l) in no) assertFalse(Subject(f).matches(l), "$f !~ $l")
}

@Test
fun subjectValueClassValidates() {
    assertEquals("orders.>", Subject("orders.>").text)
    assertFalse(Subject("orders.>").isLiteral)
    assertEquals("invalid subject 'a..b'", assertFailsWith<IllegalArgumentException> { Subject("a..b") }.message)
}
