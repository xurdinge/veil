package app.veil.entry

import app.veil.core.SearchEngine
import org.junit.Assert.*
import org.junit.Test

class SystemEntryTest {
    private val engine = SearchEngine("fixture","Fixture","https://search.example/?q=%s")
    @Test fun linksAndInternationalDomainsOpenAsWebPages() {
        assertEquals("https://example.com/path",SystemEntry.Text("example.com/path").url(engine))
        assertEquals("http://localhost:8080/test",SystemEntry.Text("http://localhost:8080/test").url(engine))
        assertEquals("https://xn--fsqu00a.xn--0zwm56d/页面",SystemEntry.Text("https://例子.测试/页面").url(engine))
    }
    @Test fun externalTextAlwaysUsesTheDefaultEngineAndKeepsShortcutsLiteral() {
        assertEquals(engine.urlFor("b cats and dogs"),SystemEntry.Text("b cats and dogs").url(engine))
        assertEquals(engine.urlFor("private-space-code"),SystemEntry.Text("private-space-code").url(engine))
        assertEquals(engine.urlFor("Title\nhttps://example.com"),SystemEntry.Text("Title\nhttps://example.com").url(engine))
    }
    @Test fun externalTextDoesNotExecuteInternalOrActiveSchemes() {
        for (value in listOf("javascript:alert(1)","data:text/html,test","file:///sdcard/a","intent://x#Intent;end","moz-extension://id/page.html","about:config")) {
            assertEquals(engine.urlFor(value),SystemEntry.Text(value).url(engine))
        }
    }
    @Test fun handoffsCanBeConsumedExactlyOnceAndDoNotSurviveAProcess() {
        val inbox = OneShotEntries { 10 }
        val token = inbox.put(SystemEntry.Text("one use"))
        assertNull(OneShotEntries { 10 }.take(token))
        assertNull(inbox.take("unknown"))
        assertEquals("one use",inbox.take(token)?.value)
        assertNull(inbox.take(token))
    }
    @Test fun abandonedAndFailedHandoffsReleaseTheirContents() {
        var now = 0L
        val inbox = OneShotEntries { now }
        val expired = inbox.put(SystemEntry.Text("expired"))
        val removed = inbox.put(SystemEntry.Text("failed launch"))
        inbox.discard(removed); assertNull(inbox.take(removed))
        now = OneShotEntries.TTL
        assertNull(inbox.take(expired))
    }
    @Test fun aBurstOfUnconsumedHandoffsIsBounded() {
        val inbox = OneShotEntries { 0 }
        val first = inbox.put(SystemEntry.Text("old"))
        val rest = (1..4).map { inbox.put(SystemEntry.Text(it.toString())) }
        assertNull(inbox.take(first))
        assertEquals(listOf("1","2","3","4"),rest.map { inbox.take(it)?.value })
    }
}
