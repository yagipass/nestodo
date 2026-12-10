package io.github.yagipass.nestodo.domain

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val MILK = "🥛"
private const val EGG = "🥚"

class JumpTest {
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val now = Instant.parse("2026-12-10T06:00:00Z")
    private val outline =
        outlineOf(
            listOf(
                todo(1, "Home", collapsed = true),
                todo(2, "Kitchen", parent = 1, collapsed = true),
                todo(3, "Replace the fan filter", parent = 2),
                todo(4, "Tidy the fridge", parent = 2, position = 1, done = true),
                todo(5, "Window cleaning", parent = 1, position = 1),
                todo(6, "Kids", position = 1),
                todo(7, "Yuto", parent = 6),
                todo(8, "Winter course sign-up", parent = 7),
                todo(9, "Fix the bike brakes", parent = 7, position = 1, done = true),
                todo(10, "Filter coffee", position = 2),
                todo(11, "Fridge magnets", position = 3),
                todo(12, "Home window film", position = 4),
            )
        )

    private fun recent(id: Long, kind: Recent.Kind, at: String, via: Via? = null) =
        Recent(id, kind, Instant.parse(at), via)

    private fun search(query: String, recent: List<Long> = emptyList()) =
        outline.matching(tokensOf(query), recent)

    private fun List<JumpLine>.render(): List<String> = map {
        when (it) {
            is JumpLine.Heading -> it.text
            is JumpLine.Muted -> "(${it.text})"
            is JumpLine.Pick ->
                listOfNotNull(
                        "  ${it.key}",
                        it.stamp?.let { stamp -> "${stamp.time} / ${stamp.verb}" },
                        it.excerpt?.text,
                    )
                    .joinToString(" ")
        }
    }

    @Test
    fun `a todo is found by words from the titles above it as well as its own, so a leaf is told apart by where it sits`() {
        assertEquals(listOf(3L), search("kitchen filter"))
        assertEquals(listOf(3L, 10L), search("filter"))
    }

    @Test
    fun `words are matched whatever their case and however they are spaced, so typing fast still finds the todo`() {
        assertEquals(listOf(3L), search("  KITCHEN   Filter "))
    }

    @Test
    fun `todos inside collapsed parents and completed todos are found too, since the point is to reach todos out of sight`() {
        assertEquals(listOf(11L, 4L), search("fridge"))
    }

    @Test
    fun `open todos come before completed ones, so the work still to do is at the top`() {
        assertEquals(listOf(11L, 4L), search("fridge", recent = listOf(4)))
    }

    @Test
    fun `todos whose own title holds more of the words come first, ahead of recent work, so the todo meant is at the top`() {
        assertEquals(listOf(12L, 5L), search("home window", recent = listOf(5)))
    }

    @Test
    fun `among equal matches, recent work comes first and the rest keep the outline's order`() {
        assertEquals(listOf(10L, 3L), search("filter", recent = listOf(10, 3)))
        assertEquals(listOf(3L, 10L), search("filter", recent = listOf(8)))
    }

    @Test
    fun `a blank query finds nothing, so the recent work is shown instead`() {
        assertEquals(emptyList<Long>(), search("   "))
    }

    @Test
    fun `every word typed is marked wherever it is, whatever its case, and overlapping marks join into one`() {
        assertEquals(
            listOf(0 until 3, 26 until 32),
            marksOf("Kitchen › Replace the fan filter", listOf("filter", "KIT")),
        )
        assertEquals(listOf(0 until 7), marksOf("Filtered", listOf("filter", "tere")))
    }

    @Test
    fun `recent work is grouped by the phone's calendar day, so something done after midnight here is Today even while it is yesterday in UTC`() {
        val lines =
            outline.recentLines(
                listOf(
                    recent(3, Recent.Kind.Commented, "2026-12-10T05:32:00Z"),
                    recent(8, Recent.Kind.Created, "2026-12-09T15:30:00Z"),
                    recent(9, Recent.Kind.Completed, "2026-12-09T03:30:00Z"),
                ),
                failed = false,
                onlyOpen = false,
                now,
                tokyo,
            )

        assertEquals(
            listOf(
                "Today",
                "  3 14:32 / commented",
                "  8 00:30 / added",
                "Yesterday",
                "  9 12:30 / completed",
            ),
            lines.render(),
        )
    }

    @Test
    fun `This week holds the five days before yesterday and older work is Earlier, each with the weekday or date instead of the time`() {
        val lines =
            outline.recentLines(
                listOf(
                    recent(5, Recent.Kind.Renamed, "2026-12-08T07:40:00Z"),
                    recent(10, Recent.Kind.Reopened, "2026-12-04T01:00:00Z"),
                    recent(11, Recent.Kind.Created, "2026-12-03T14:00:00Z"),
                    recent(12, Recent.Kind.Created, "2025-12-31T03:00:00Z"),
                ),
                failed = false,
                onlyOpen = false,
                now,
                tokyo,
            )

        assertEquals(
            listOf(
                "This week",
                "  5 Tue / renamed",
                "  10 Fri / reopened",
                "Earlier",
                "  11 Dec 3 / added",
                "  12 Dec 31, 2025 / added",
            ),
            lines.render(),
        )
    }

    @Test
    fun `work on todos no longer in the outline is skipped, so no row points at nothing`() {
        val lines =
            outline.recentLines(
                listOf(
                    recent(99, Recent.Kind.Commented, "2026-12-10T05:00:00Z"),
                    recent(3, Recent.Kind.Commented, "2026-12-10T04:00:00Z"),
                ),
                failed = false,
                onlyOpen = false,
                now,
                tokyo,
            )

        assertEquals(listOf("Today", "  3 13:00 / commented"), lines.render())
    }

    @Test
    fun `Open hides completed todos and leaves out a day with nothing left, so only the work still to do is listed`() {
        val lines =
            outline.recentLines(
                listOf(
                    recent(3, Recent.Kind.Commented, "2026-12-10T05:32:00Z"),
                    recent(9, Recent.Kind.Completed, "2026-12-09T03:30:00Z"),
                ),
                failed = false,
                onlyOpen = true,
                now,
                tokyo,
            )

        assertEquals(listOf("Today", "  3 14:32 / commented"), lines.render())
    }

    @Test
    fun `recent work that failed to load says so above what was loaded before, so the cause is clear while search still works`() {
        val lines =
            outline.recentLines(
                listOf(recent(3, Recent.Kind.Commented, "2026-12-10T05:32:00Z")),
                failed = true,
                onlyOpen = false,
                now,
                tokyo,
            )

        assertEquals(
            listOf("(Couldn't load recent work.)", "Today", "  3 14:32 / commented"),
            lines.render(),
        )
    }

    @Test
    fun `each kind of change reads as what was done, and Claude's comments name Claude, so work done over MCP is told apart`() {
        fun verb(kind: Recent.Kind, via: Via? = null) =
            recent(3, kind, "2026-12-10T05:00:00Z", via).stamp(now, tokyo, withDay = false)

        assertEquals(
            listOf(
                "added",
                "renamed",
                "completed",
                "reopened",
                "commented",
                "edited a comment",
                "commented",
                "Claude commented",
                "Claude edited a comment",
            ),
            listOf(
                    verb(Recent.Kind.Created),
                    verb(Recent.Kind.Renamed),
                    verb(Recent.Kind.Completed),
                    verb(Recent.Kind.Reopened),
                    verb(Recent.Kind.Commented),
                    verb(Recent.Kind.CommentEdited),
                    verb(Recent.Kind.Commented, Via.App),
                    verb(Recent.Kind.Commented, Via.Mcp),
                    verb(Recent.Kind.CommentEdited, Via.Mcp),
                )
                .map { it.verb },
        )
        assertTrue(verb(Recent.Kind.Commented, Via.Mcp).claude)
        assertFalse(verb(Recent.Kind.Commented, Via.App).claude)
    }

    @Test
    fun `search results carry the day with today's and yesterday's times, since they are not grouped by day`() {
        val recent =
            listOf(
                recent(3, Recent.Kind.Commented, "2026-12-10T05:32:00Z"),
                recent(10, Recent.Kind.Created, "2026-12-09T03:30:00Z"),
            )

        assertEquals(
            listOf("Todos", "  3 Today 14:32 / commented", "  10 Yesterday 12:30 / added"),
            outline.searchLines("filter", recent, null, now, tokyo).render(),
        )
        assertEquals(
            listOf("Todos", "  5", "  12"),
            outline.searchLines("window", recent, null, now, tokyo).render(),
        )
    }

    @Test
    fun `comment matches follow the todo matches and a todo can be in both, so a match in a comment is never hidden by its title`() {
        val found = Found("filter", listOf(CommentHit(3, "Ordered the filter today.")))

        assertEquals(
            listOf("Todos", "  3", "  10", "Comments", "  3 Ordered the filter today."),
            outline.searchLines(" filter ", emptyList(), found, now, tokyo).render(),
        )
    }

    @Test
    fun `comment matches on todos missing from the outline are skipped and at most five are shown, so the todo matches stay in view`() {
        val hits = listOf(99L, 1, 2, 3, 4, 5, 6, 7).map { CommentHit(it, "bought tape") }

        val lines = outline.searchLines("tape", emptyList(), Found("tape", hits), now, tokyo)

        assertEquals(
            listOf("Comments", "  1", "  2", "  3", "  4", "  5"),
            lines.render().map { it.removeSuffix(" bought tape") },
        )
    }

    @Test
    fun `comment matches for an earlier query are not shown, so a slow answer never lists comments that do not match what is typed`() {
        val found = Found("fil", listOf(CommentHit(8, "fill in the form")))

        assertEquals(
            listOf("Todos", "  3", "  10"),
            outline.searchLines("filter", emptyList(), found, now, tokyo).render(),
        )
    }

    @Test
    fun `No matches shows only once the comment search has answered, so it never flashes up while a comment may still match`() {
        assertEquals(
            emptyList<String>(),
            outline.searchLines("zebra", emptyList(), null, now, tokyo).render(),
        )
        assertEquals(
            listOf("(No matches.)"),
            outline
                .searchLines("zebra", emptyList(), Found("zebra", emptyList()), now, tokyo)
                .render(),
        )
    }

    @Test
    fun `a failed comment search says so instead of No matches, since the comments were never searched and one may still match`() {
        val failed = Found("zebra", emptyList(), failed = true)

        assertEquals(
            listOf("(Couldn't search comments.)"),
            outline.searchLines("zebra", emptyList(), failed, now, tokyo).render(),
        )
    }

    @Test
    fun `a failed comment search is reported where the comment matches would be, below the todo matches, which still work`() {
        val failed = Found("filter", emptyList(), failed = true)

        assertEquals(
            listOf("Todos", "  3", "  10", "(Couldn't search comments.)"),
            outline.searchLines("filter", emptyList(), failed, now, tokyo).render(),
        )
    }

    @Test
    fun `a failed search for an earlier query is not reported, so the search for what is typed now is not called failed before it answers`() {
        val failed = Found("zebr", emptyList(), failed = true)

        assertEquals(
            emptyList<String>(),
            outline.searchLines("zebra", emptyList(), failed, now, tokyo).render(),
        )
    }

    @Test
    fun `the excerpt starts shortly before the match and is cut with an ellipsis, so the match shows on a short line`() {
        val comment =
            "We asked two firms for quotes this week. Firm A charges 4,200 yen a month " +
                "and firm B charges 3,850 yen; the difference is flood cover."

        val excerpt = excerptOf(comment, "FIRM b")

        assertEquals("…en a month and firm B charges 3,850 yen; the diffe…", excerpt.text)
        assertEquals(listOf(16 until 22), excerpt.marks)
    }

    @Test
    fun `a match near either end is shown without an ellipsis on that side`() {
        assertEquals(
            "Ordered the filter. It arrives on Friday, so fit i…",
            excerptOf("Ordered the filter. It arrives on Friday, so fit it on Saturday.", "filter")
                .text,
        )
        assertEquals(
            "… difference is flood cover.",
            excerptOf("Firm B charges 3,850 yen; the difference is flood cover.", "flood").text,
        )
    }

    @Test
    fun `line breaks in a comment become spaces, so the excerpt reads as one line`() {
        assertEquals(
            "…r XX-123 fits. Ordered it today, arrives Friday.",
            excerptOf("Filter XX-123 fits.\nOrdered it today,\n\narrives Friday.", "ordered").text,
        )
    }

    @Test
    fun `the excerpt never cuts an emoji in half`() {
        assertEquals(
            MILK + "x".repeat(14) + "milk",
            excerptOf(MILK + "x".repeat(14) + "milk", "milk").text,
        )
        assertEquals(
            "milk" + "y".repeat(45) + EGG + "…",
            excerptOf("milk" + "y".repeat(45) + EGG + "zzz", "milk").text,
        )
    }

    @Test
    fun `jumping into collapsed parents expands each of them in one edit, the change made by expanding by hand, so it syncs and undoes as one`() {
        assertEquals(
            Edit(listOf(Change.Collapse(1, false), Change.Collapse(2, false)), caret = null),
            outline.expandTo(3),
        )
    }

    @Test
    fun `only the parents are expanded, so a collapsed todo jumped to keeps its own children folded`() {
        assertEquals(Edit(listOf(Change.Collapse(1, false)), caret = null), outline.expandTo(2))
        assertNull(outline.expandTo(8))
    }

    @Test
    fun `a todo counts as completed for Show completed when it or a parent is done, since either hides it`() {
        val underDone = outlineOf(listOf(todo(1, "Trip", done = true), todo(2, "Pack", parent = 1)))

        assertTrue(outline.inCompleted(9))
        assertFalse(outline.inCompleted(8))
        assertTrue(underDone.inCompleted(2))
    }
}
