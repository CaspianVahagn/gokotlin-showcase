// Port of parser/attribute_test.go.
package goktmark.parser

import goktmark.text.newDecoder
import goktmark.text.newReader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

class AttributeTest {
    @Test
    fun unquotedAttribute() {
        var source = "{key=value&quot;}".toByteArray()
        var attrs = assertNotNull(parseAttributes(newReader(source, newDecoder())), "failed to parse attributes")
        // if value contains entity reference, it must be an instance of StringMultiLineValue
        assertEquals(1, attrs.size)
        assertEquals("key", attrs[0].name)
        assertEquals("value\"", attrs[0].value.value(source))
        assertEquals("value&quot;", attrs[0].value.str(source))
        assertFalse(attrs[0].value.isOwned(), "expected attribute value to be not owned, but it is")

        source = "{key=value}".toByteArray()
        attrs = assertNotNull(parseAttributes(newReader(source, newDecoder())), "failed to parse attributes")
        // if value does not contain entity reference, it must be an instance of IndexMultiLineValue
        assertEquals(1, attrs.size)
        assertEquals("key", attrs[0].name)
        assertEquals("value", attrs[0].value.str(source))
        assertFalse(attrs[0].value.isOwned(), "expected attribute value to be not owned, but it is")
    }

    @Test
    fun quotedAttribute() {
        val source = "{key=\"value\"}".toByteArray()
        val attrs = assertNotNull(parseAttributes(newReader(source, newDecoder())), "failed to parse attributes")
        assertEquals(1, attrs.size)
        assertEquals("key", attrs[0].name)
        assertEquals("value", attrs[0].value.str(source))
        assertFalse(attrs[0].value.isOwned(), "expected attribute value to be not owned, but it is")
    }

    @Test
    fun idAndClassAttributes() {
        val source = "{#id .class1 .class2}".toByteArray()
        val attrs = assertNotNull(parseAttributes(newReader(source, newDecoder())), "failed to parse attributes")
        assertEquals(2, attrs.size)
        assertEquals("id", attrs[0].name)
        assertEquals("id", attrs[0].value.str(source))
        assertEquals("class", attrs[1].name)
        assertEquals("class1 class2", attrs[1].value.str(source))
    }

    @Test
    fun multiLineAttributes() {
        val source = "{value=\"aaa\n   bbb\"}".toByteArray()
        val attrs = assertNotNull(parseAttributes(newReader(source, newDecoder())), "failed to parse attributes")
        assertEquals(1, attrs.size)
        assertEquals("value", attrs[0].name)
        assertEquals("aaa\n   bbb", attrs[0].value.str(source))
        assertFalse(attrs[0].value.isOwned(), "expected attribute value to be not owned, but it is")
    }
}
