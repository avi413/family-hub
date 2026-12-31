package il.family.hub.sched

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskInfoTest {
    @Test fun finds_a_zoom_link_inside_hebrew_text() {
        val l = taskLinks("להצטרף לשיעור: https://us02web.zoom.us/j/123456789?pwd=abc ובסוף לשלוח")
        assertEquals(1, l.size)
        assertEquals("https://us02web.zoom.us/j/123456789?pwd=abc", l[0].url)
        assertEquals("🎥 הצטרפות לזום", l[0].label)
    }

    @Test fun drops_a_trailing_dot_and_brackets() {
        assertEquals("https://example.com/a", taskLinks("(https://example.com/a).")[0].url)
    }

    @Test fun reads_a_link_without_a_scheme_and_dedupes() {
        val l = taskLinks("zoom.us/j/5550001 וגם https://zoom.us/j/5550001", "meet.google.com/abc-defg-hij")
        assertEquals(2, l.size)
        assertEquals("https://zoom.us/j/5550001", l[0].url)
        assertEquals("🎥 הצטרפות ל-Meet", l[1].label)
    }

    @Test fun a_plain_site_gets_its_name() {
        assertEquals("🔗 school.example.org", taskLinks("ראו https://www.school.example.org/news")[0].label.replace("www.", ""))
    }

    @Test fun text_without_links_has_none() {
        assertTrue(taskLinks("להביא חלב ולחם").isEmpty())
    }

    @Test fun a_link_is_marked_where_it_stands() {
        val text = "פרטים: http://example.com/4ab .  תודה, www.example.org/x."
        val s = linkSpans(text)
        assertEquals(listOf("http://example.com/4ab", "www.example.org/x"), s.map { text.substring(it.first) })
        assertEquals("https://www.example.org/x", s[1].second)
    }
}
