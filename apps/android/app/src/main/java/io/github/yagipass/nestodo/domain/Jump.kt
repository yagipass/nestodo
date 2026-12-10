package io.github.yagipass.nestodo.domain

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class Recent(
    val id: Long,
    val kind: Kind,
    @Serializable(with = InstantText::class) val at: Instant,
    val via: Via? = null,
) {
    @Serializable
    enum class Kind {
        @SerialName("created") Created,
        @SerialName("renamed") Renamed,
        @SerialName("completed") Completed,
        @SerialName("reopened") Reopened,
        @SerialName("commented") Commented,
        @SerialName("comment_edited") CommentEdited,
    }
}

@Serializable data class CommentHit(val id: Long, val comment: String)

data class Found(val query: String, val hits: List<CommentHit>, val failed: Boolean = false)

enum class Period(val label: String) {
    Today("Today"),
    Yesterday("Yesterday"),
    ThisWeek("This week"),
    Earlier("Earlier"),
}

data class Stamp(val time: String, val verb: String, val claude: Boolean)

data class Excerpt(val text: String, val marks: List<IntRange>)

sealed interface JumpLine {
    data class Heading(val text: String) : JumpLine

    data class Pick(val key: Long, val stamp: Stamp?, val excerpt: Excerpt? = null) : JumpLine

    data class Muted(val text: String) : JumpLine
}

const val MAX_COMMENT_HITS = 5

private const val EXCERPT_LEAD = 15

private const val EXCERPT_LENGTH = 50

private val Spaces = Regex("\\s+")

private val WEEKDAY = DateTimeFormatter.ofPattern("EEE", Locale.US)

fun tokensOf(query: String): List<String> = query.trim().split(Spaces).filter { it.isNotEmpty() }

fun marksOf(text: String, tokens: List<String>): List<IntRange> {
    val marked = BooleanArray(text.length)
    for (token in tokens.filter { it.isNotEmpty() }) {
        var at = text.indexOf(token, ignoreCase = true)
        while (at >= 0) {
            marked.fill(true, at, at + token.length)
            at = text.indexOf(token, at + token.length, ignoreCase = true)
        }
    }
    return buildList {
        var start = -1
        for (i in 0..text.length) {
            val on = i < text.length && marked[i]
            if (on && start < 0) start = i
            if (!on && start >= 0) {
                add(start until i)
                start = -1
            }
        }
    }
}

fun Outline.matching(tokens: List<String>, recent: List<Long>): List<Long> {
    if (tokens.isEmpty()) return emptyList()
    val rank = HashMap<Long, Int>()
    recent.forEachIndexed { index, key -> rank.putIfAbsent(key, index) }
    class Match(val key: Long, val completed: Boolean, val inTitle: Int)
    val found = mutableListOf<Match>()
    fun walk(parent: Long?, above: List<String>) {
        for (key in children(parent)) {
            val node = this[key] ?: continue
            val title = node.title
            if (
                tokens.all { token ->
                    title.contains(token, ignoreCase = true) ||
                        above.any { it.contains(token, ignoreCase = true) }
                }
            ) {
                val inTitle = tokens.count { title.contains(it, ignoreCase = true) }
                found += Match(key, node.completed, inTitle)
            }
            walk(key, above + title)
        }
    }
    walk(null, emptyList())
    return found
        .sortedWith(
            compareBy<Match>({ it.completed }, { -it.inTitle }, { rank[it.key] ?: Int.MAX_VALUE })
        )
        .map { it.key }
}

fun periodOf(at: Instant, now: Instant, zone: ZoneId): Period {
    val today = LocalDate.ofInstant(now, zone)
    val day = LocalDate.ofInstant(at, zone)
    return when {
        !day.isBefore(today) -> Period.Today
        day == today.minusDays(1) -> Period.Yesterday
        !day.isBefore(today.minusDays(6)) -> Period.ThisWeek
        else -> Period.Earlier
    }
}

fun Recent.stamp(now: Instant, zone: ZoneId, withDay: Boolean): Stamp {
    val local = at.atZone(zone)
    val clock = CLOCK.format(local)
    val time =
        when (periodOf(at, now, zone)) {
            Period.Today -> if (withDay) "Today $clock" else clock
            Period.Yesterday -> if (withDay) "Yesterday $clock" else clock
            Period.ThisWeek -> WEEKDAY.format(local)
            Period.Earlier ->
                if (local.year == now.atZone(zone).year) THIS_YEAR.format(local)
                else OTHER_YEAR.format(local)
        }
    val claude = via == Via.Mcp
    val verb =
        when (kind) {
            Recent.Kind.Created -> "added"
            Recent.Kind.Renamed -> "renamed"
            Recent.Kind.Completed -> "completed"
            Recent.Kind.Reopened -> "reopened"
            Recent.Kind.Commented -> if (claude) "Claude commented" else "commented"
            Recent.Kind.CommentEdited ->
                if (claude) "Claude edited a comment" else "edited a comment"
        }
    return Stamp(time, verb, claude)
}

fun excerptOf(comment: String, query: String): Excerpt {
    val text = comment.trim().replace(Spaces, " ")
    val match = query.trim().replace(Spaces, " ")
    val at = text.indexOf(match, ignoreCase = true).coerceAtLeast(0)
    var start = (at - EXCERPT_LEAD).coerceAtLeast(0)
    var end = minOf(text.length, maxOf(start + EXCERPT_LENGTH, at + match.length))
    if (start > 0 && text[start].isLowSurrogate()) start -= 1
    if (end < text.length && text[end - 1].isHighSurrogate()) end += 1
    val shown =
        (if (start > 0) "…" else "") +
            text.substring(start, end) +
            (if (end < text.length) "…" else "")
    return Excerpt(shown, marksOf(shown, listOf(match)))
}

fun Outline.expandTo(key: Long): Edit? {
    val folded = ancestors(key).filter { this[it]?.collapsed == true }
    if (folded.isEmpty()) return null
    return Edit(folded.map { Change.Collapse(it, false) }, caret = null)
}

fun Outline.inCompleted(key: Long): Boolean =
    (ancestors(key) + key).any { this[it]?.completed == true }

fun Outline.recentLines(
    recent: List<Recent>?,
    failed: Boolean,
    onlyOpen: Boolean,
    now: Instant,
    zone: ZoneId,
): List<JumpLine> = buildList {
    if (failed) add(JumpLine.Muted("Couldn't load recent work."))
    val shown =
        recent.orEmpty().filter { item ->
            val node = this@recentLines[item.id]
            node != null && !(onlyOpen && node.completed)
        }
    val groups = shown.groupBy { periodOf(it.at, now, zone) }
    for (period in Period.entries) {
        val items = groups[period] ?: continue
        add(JumpLine.Heading(period.label))
        items.forEach { add(JumpLine.Pick(it.id, it.stamp(now, zone, withDay = false))) }
    }
}

fun Outline.searchLines(
    query: String,
    recent: List<Recent>,
    found: Found?,
    now: Instant,
    zone: ZoneId,
): List<JumpLine> = buildList {
    val latest = recent.distinctBy { it.id }.associateBy { it.id }
    val todos = matching(tokensOf(query), recent.map { it.id })
    if (todos.isNotEmpty()) {
        add(JumpLine.Heading("Todos"))
        todos.forEach { add(JumpLine.Pick(it, latest[it]?.stamp(now, zone, withDay = true))) }
    }
    val answered = found?.takeIf { it.query == query.trim() }
    val comments =
        answered
            ?.hits
            .orEmpty()
            .filter { it.id in this@searchLines }
            .distinctBy { it.id }
            .take(MAX_COMMENT_HITS)
    if (answered != null && comments.isNotEmpty()) {
        add(JumpLine.Heading("Comments"))
        comments.forEach {
            add(JumpLine.Pick(it.id, null, excerptOf(it.comment, answered.query)))
        }
    }
    if (answered?.failed == true) {
        add(JumpLine.Muted("Couldn't search comments."))
    } else if (answered != null && todos.isEmpty() && comments.isEmpty()) {
        add(JumpLine.Muted("No matches."))
    }
}
