package io.github.yagipass.nestodo.ui

import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.unit.dp
import io.github.yagipass.nestodo.CommentsState
import io.github.yagipass.nestodo.domain.Pending
import io.github.yagipass.nestodo.domain.TimelineItem
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class CommentSheetTest {
    private val now = Instant.parse("2026-11-16T05:00:00Z")
    private val utc = ZoneId.of("UTC")
    private val created =
        TimelineItem.Event(TimelineItem.Event.Kind.Created, Instant.parse("2026-11-16T02:00:00Z"))

    private fun kinds(comments: CommentsState) =
        logLines(comments, now, utc).map {
            when (it) {
                is LogLine.Date -> "date ${it.label}"
                is LogLine.Item -> it.stamped.entry::class.simpleName
                LogLine.Unwritten -> "unwritten"
                LogLine.Unloaded -> "unloaded"
            }
        }

    private fun trail(
        path: List<Crumb>,
        draws: (String) -> Boolean = { true },
        onPick: (Long) -> Unit = {},
    ) = crumbText(path, draws, styles = null, onPick)

    private fun posts(
        shift: Boolean = false,
        ctrl: Boolean = false,
        meta: Boolean = false,
        hardware: Boolean = true,
    ) = isPostKey(enter = true, shift, ctrl, meta, alt = false, hardware)

    @Test
    fun `each parent's icon leads its name in the trail above the comments, so the parents are known at a glance as in the outline`() {
        val text =
            trail(
                listOf(
                    Crumb(1, "Home", "🏠"),
                    Crumb(2, "Pets", "image:img1"),
                    Crumb(3, "Mike", null),
                )
            )

        assertEquals("\uFFFC\u202FHome › \uFFFC\u202FPets › Mike", text.text)
        assertEquals(
            listOf(0 to "🏠", 9 to "image:img1"),
            text.getStringAnnotations(0, text.length).map { it.start to it.item },
        )
    }

    @Test
    fun `a parent whose image is not shown yet keeps just its name in the trail, with no gap left where the icon would be`() {
        val text =
            trail(listOf(Crumb(2, "Pets", "image:gone"), Crumb(3, "Mike", null)), draws = { false })

        assertEquals("Pets › Mike", text.text)
    }

    @Test
    fun `each parent in the trail, its icon included, jumps to that parent, while the separators do not, so a tap lands on the todo it touches`() {
        val picked = mutableListOf<Long>()
        val text =
            trail(listOf(Crumb(1, "Home", "🏠"), Crumb(3, "Mike", null)), onPick = { picked += it })

        val links = text.getLinkAnnotations(0, text.length)
        assertEquals(
            listOf("\uFFFC\u202FHome", "Mike"),
            links.map { text.text.substring(it.start, it.end) },
        )
        links.forEach {
            (it.item as LinkAnnotation.Clickable).linkInteractionListener!!.onClick(it.item)
        }
        assertEquals(listOf(1L, 3L), picked)
    }

    @Test
    fun `a picture on a comment keeps its own shape, so a wide screenshot is shown whole rather than cut to a square`() {
        assertEquals(108.dp, thumbnailWidth(72.dp, pictureWidth = 1200, pictureHeight = 800))
    }

    @Test
    fun `a phone screenshot on a comment is shown no narrower than a finger can tap to open it`() {
        assertEquals(48.dp, thumbnailWidth(72.dp, pictureWidth = 1080, pictureHeight = 2400))
    }

    @Test
    fun `a hardware keyboard posts with Enter, and with Ctrl or Cmd+Enter for those used to it from other apps`() {
        assertEquals(
            listOf(true, true, true),
            listOf(posts(), posts(ctrl = true), posts(meta = true)),
        )
    }

    @Test
    fun `Shift+Enter is left to the field, so a comment typed on a hardware keyboard can have more than one line`() {
        assertEquals(false, posts(shift = true))
    }

    @Test
    fun `Enter from the on-screen keyboard is left to the field, since it is the only key that starts a new line there`() {
        assertEquals(false, posts(hardware = false))
    }

    @Test
    fun `a card for a page without a title names the site and shows the path, so two links to one site can be told apart`() {
        assertEquals(
            listOf(
                CardText("example.com", "/pull/296"),
                CardText("example.com", "/pull/301"),
            ),
            listOf(
                cardText("https://www.example.com/pull/296", title = null, loading = false),
                cardText("https://www.example.com/pull/301", title = null, loading = false),
            ),
        )
    }

    @Test
    fun `a card for a page with a title leads with the title and names the site under it, so the member knows where the link goes`() {
        assertEquals(
            CardText("Fluffy pancakes", "example.com"),
            cardText("https://example.com/pancakes", title = "Fluffy pancakes", loading = false),
        )
    }

    @Test
    fun `a card still waiting for its page shows no title yet, so the site's name is not shown as the title and then replaced`() {
        assertEquals(
            CardText(null, "example.com"),
            cardText("https://example.com/pancakes", title = null, loading = true),
        )
    }

    @Test
    fun `a log with only its events invites the member to write under them, so an empty log does not look broken`() {
        assertEquals(
            listOf("date Today", "Event", "unwritten"),
            kinds(CommentsState(4, done = false, items = listOf(created))),
        )
    }

    @Test
    fun `a comment still being sent already counts as written, so the invitation does not sit under it`() {
        val sending = Pending(-1, "Call at 9", Instant.parse("2026-11-16T03:00:00Z"))
        assertEquals(
            listOf("date Today", "Event", "Pending"),
            kinds(CommentsState(4, done = false, items = listOf(created), local = listOf(sending))),
        )
    }

    @Test
    fun `a log that fails to refresh keeps what it showed and says so at its newest end, so the member knows it may be out of date and can try again`() {
        assertEquals(
            listOf("date Today", "Event", "unwritten", "unloaded"),
            kinds(CommentsState(4, done = false, items = listOf(created), failed = true)),
        )
    }

    @Test
    fun `a comment being sent shows before the log has loaded, so the text just posted does not seem to vanish`() {
        val sending = Pending(-1, "Call at 9", Instant.parse("2026-11-16T03:00:00Z"))
        assertEquals(
            listOf("date Today", "Pending"),
            kinds(CommentsState(4, done = false, local = listOf(sending))),
        )
    }

    @Test
    fun `a log that could not load says so instead of looking empty, so the member can try again`() {
        assertEquals(listOf("unloaded"), kinds(CommentsState(4, done = false, failed = true)))
    }

    @Test
    fun `nothing is shown while the log loads, so the invitation never flashes before the comments arrive`() {
        assertEquals(emptyList<String>(), kinds(CommentsState(4, done = false)))
    }
}
