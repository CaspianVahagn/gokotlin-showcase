import gokotlin.httptest.bodyText
import gokotlin.json.decodeJson
import kotlin.test.Test
import kotlin.test.assertEquals

class TagTest {
    @Test
    fun getTagsEmptyListIsAnArrayNotNull() {
        val rec = newApp().get("/api/tags")
        assertEquals(200, rec.code)
        assertEquals("application/json", rec.header().get("Content-Type"))
        assertEquals("""{"tags":[]}""" + "\n", rec.bodyText())
    }

    @Test
    fun getTagsSortedAndUnique() {
        val app = newApp()
        val alice = app.register("alice")
        app.createArticle(alice, "One", listOf("zebra", "apple"))
        app.createArticle(alice, "Two", listOf("apple", "mango"))
        assertEquals(listOf("apple", "mango", "zebra"), app.get("/api/tags").bodyText().decodeJson(TagsView()).tags)
    }
}
