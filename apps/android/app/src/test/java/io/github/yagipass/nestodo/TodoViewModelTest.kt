package io.github.yagipass.nestodo

import android.content.ActivityNotFoundException
import io.github.yagipass.nestodo.access.DeviceLockedException
import io.github.yagipass.nestodo.data.ApiException
import io.github.yagipass.nestodo.data.Screen
import io.github.yagipass.nestodo.domain.Appearance
import io.github.yagipass.nestodo.domain.Attachment
import io.github.yagipass.nestodo.domain.Caret
import io.github.yagipass.nestodo.domain.CommentHit
import io.github.yagipass.nestodo.domain.Found
import io.github.yagipass.nestodo.domain.LinkPreview
import io.github.yagipass.nestodo.domain.Pending
import io.github.yagipass.nestodo.domain.Profile
import io.github.yagipass.nestodo.domain.Recent
import io.github.yagipass.nestodo.domain.TimelineItem
import io.github.yagipass.nestodo.domain.Todo
import io.github.yagipass.nestodo.domain.Webhook
import io.github.yagipass.nestodo.domain.WebhookEdit
import io.github.yagipass.nestodo.domain.WebhookForm
import io.github.yagipass.nestodo.domain.WebhookHeader
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val TOOTH = "\uD83E\uDDB7"
private const val MILK = "\uD83E\uDD5B"
private const val EGG = "\uD83E\uDD5A"
private const val CALENDAR = "\uD83D\uDCC5"

@OptIn(ExperimentalCoroutinesApi::class)
class TodoViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val groceries = Todo(1, null, 0, "Groceries")
    private val milk = Todo(2, 1, 0, "Milk")
    private val eggs = Todo(3, 1, 1, "Eggs")
    private val dentist = Todo(4, null, 1, "Dentist")
    private val repository = FakeRepository(listOf(groceries, milk, eggs, dentist))
    private val original = listOf("Groceries", "  Milk", "  Eggs", "Dentist")
    private val settings = FakeSettings()
    private val cache = FakeOutlineCache()
    private val backend = FakeBackend(repository)
    private val opened = mutableListOf<HttpUrl>()
    private val now = Instant.parse("2026-11-16T05:00:00Z")
    private val created = TimelineItem.Event(TimelineItem.Event.Kind.Created, POSTED)

    private fun backendAt(base: HttpUrl) = backend.also { opened += base }

    private fun viewModel() =
        TodoViewModel(
                ::backendAt,
                settings,
                cache,
                timeZone = { "Asia/Tokyo" },
                timeSource = dispatcher.scheduler.timeSource,
                now = { now },
            )
            .also { repository.calls.clear() }

    private fun TodoViewModel.outline(): List<String> =
        state.value.rows.map { "  ".repeat(it.depth) + it.title }

    private fun TodoViewModel.caretKey(): Long = state.value.caret!!.key

    private fun TodoViewModel.comments(): CommentsState = state.value.comments!!

    private fun TodoViewModel.icon(key: Long): String? = state.value.outline[key]!!.icon

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `a saved login opens straight to the outline in the order the server keeps`() {
        val state = TodoViewModel(::backendAt, settings, cache).state.value
        assertEquals(AuthState.SignedIn, state.auth)
        assertTrue(state.loaded)
        assertEquals(listOf(0, 1, 1, 0), state.rows.map { it.depth })
        assertEquals(listOf(1L, 2L, 3L, 4L), state.rows.map { it.key })
    }

    @Test
    fun `Enter shows the new row and its cursor before the server answers so typing never waits`() {
        val viewModel = viewModel()
        repository.gate = CompletableDeferred()
        viewModel.enter(2, 4)
        assertEquals(listOf("Groceries", "  Milk", "  ", "  Eggs", "Dentist"), viewModel.outline())
        assertEquals(Caret(viewModel.state.value.rows[2].key, 0), viewModel.state.value.caret)
        assertEquals(listOf("POST \"\" under 1 at 1"), repository.calls)
    }

    @Test
    fun `text typed into a new row before its create finishes is saved under the id the server assigned`() {
        val viewModel = viewModel()
        repository.gate = CompletableDeferred()
        viewModel.enter(2, 4)
        val key = viewModel.caretKey()
        viewModel.select(key, 0)
        viewModel.setTitle(key, "Butter")
        dispatcher.scheduler.advanceTimeBy(1_000)
        assertEquals(listOf("POST \"\" under 1 at 1"), repository.calls)

        repository.gate!!.complete(Unit)

        assertEquals(
            listOf("POST \"\" under 1 at 1", "PATCH 100 title \"Butter\""),
            repository.calls,
        )
        assertEquals(key, viewModel.state.value.rows[2].key)
    }

    @Test
    fun `a reload keeps the user in a row created here and saves its text under the server's id`() {
        val viewModel = viewModel()
        viewModel.enter(4, 7)
        val key = viewModel.caretKey()
        viewModel.select(key, 0)
        repository.todos = listOf(groceries, milk, eggs, dentist, Todo(100, null, 2, ""))

        viewModel.refresh()
        assertEquals(key, viewModel.state.value.editing)
        viewModel.setTitle(key, "Call at 9am")
        viewModel.blur(key)

        assertEquals(original + "Call at 9am", viewModel.outline())
        assertEquals(
            listOf(
                "POST \"\" under null at 2",
                "GET",
                "GET icons",
                "PATCH 100 title \"Call at 9am\"",
            ),
            repository.calls,
        )
    }

    @Test
    fun `typing is saved once after a pause instead of on every keystroke`() {
        val viewModel = viewModel()
        viewModel.select(2, 4)
        viewModel.setTitle(2, "Milk,")
        viewModel.setTitle(2, "Milk, oat")
        dispatcher.scheduler.advanceTimeBy(499)
        assertEquals(emptyList<String>(), repository.calls)
        dispatcher.scheduler.advanceTimeBy(2)
        assertEquals(listOf("PATCH 2 title \"Milk, oat\""), repository.calls)
    }

    @Test
    fun `leaving a row saves its text at once so nothing typed is lost when the app goes away`() {
        val viewModel = viewModel()
        viewModel.select(2, 4)
        viewModel.setTitle(2, "Oat milk")
        viewModel.blur(2)
        assertEquals(listOf("PATCH 2 title \"Oat milk\""), repository.calls)
        assertNull(viewModel.state.value.editing)
    }

    @Test
    fun `unsaved text goes to the server before a move so the server applies edits in the order made`() {
        val viewModel = viewModel()
        viewModel.select(2, 4)
        viewModel.setTitle(2, "Oat milk")
        viewModel.select(2, 8)
        viewModel.moveDown()
        assertEquals(
            listOf("PATCH 2 title \"Oat milk\"", "PATCH 2 under 1 at 1"),
            repository.calls,
        )
        assertEquals(listOf("Groceries", "  Eggs", "  Oat milk", "Dentist"), viewModel.outline())
        assertEquals(Caret(2, 8), viewModel.state.value.caret)
    }

    @Test
    fun `splitting a row saves the tail as a new row before shortening the head, so a failure in between never loses text`() {
        val viewModel = viewModel()
        viewModel.enter(4, 4)
        assertEquals(
            listOf("POST \"ist\" under null at 2", "PATCH 4 title \"Dent\""),
            repository.calls,
        )
        assertEquals(original.dropLast(1) + listOf("Dent", "ist"), viewModel.outline())
    }

    @Test
    fun `Enter twice at the end of a nested list ends the list with a row back at the outer level`() {
        val viewModel = viewModel()
        viewModel.enter(3, 4)
        viewModel.enter(viewModel.caretKey(), 0)
        assertEquals(
            listOf("POST \"\" under 1 at 2", "PATCH 100 under null at 1"),
            repository.calls,
        )
        assertEquals(original.dropLast(1) + listOf("", "Dentist"), viewModel.outline())
    }

    @Test
    fun `indenting moves the row under the previous sibling and opens it so the row stays in view`() {
        repository.todos = listOf(groceries.copy(collapsed = true), milk, eggs, dentist)
        val viewModel = viewModel()
        viewModel.select(4, 0)
        viewModel.indent()
        assertEquals(listOf("PATCH 4 under 1 at 2", "PATCH 1 collapsed false"), repository.calls)
        assertEquals(listOf("Groceries", "  Milk", "  Eggs", "  Dentist"), viewModel.outline())
    }

    @Test
    fun `moving a row under another todo sends one move and leaves the cursor on the row that took its place`() {
        val viewModel = viewModel()
        viewModel.select(2, 4)
        viewModel.startMove()
        viewModel.blur(2)
        viewModel.moveTo(4)
        assertEquals(listOf("PATCH 2 under 4 at 0"), repository.calls)
        assertEquals(listOf("Groceries", "  Eggs", "Dentist", "  Milk"), viewModel.outline())
        assertEquals(Caret(3, 4), viewModel.state.value.caret)
        assertNull(viewModel.state.value.moving)
    }

    @Test
    fun `closing the move picker without choosing returns the cursor to where it was in the row`() {
        val viewModel = viewModel()
        viewModel.select(4, 3)
        viewModel.startMove()
        viewModel.blur(4)
        viewModel.cancelMove()
        assertEquals(emptyList<String>(), repository.calls)
        assertEquals(Caret(4, 3), viewModel.state.value.caret)
        assertNull(viewModel.state.value.moving)
    }

    @Test
    fun `undoing a move puts the row back in its old place and the cursor back in it`() {
        val viewModel = viewModel()
        viewModel.select(2, 4)
        viewModel.startMove()
        viewModel.moveTo(4)
        viewModel.undo()
        assertEquals(listOf("PATCH 2 under 4 at 0", "PATCH 2 under 1 at 0"), repository.calls)
        assertEquals(original, viewModel.outline())
        assertEquals(Caret(2, 4), viewModel.state.value.caret)
    }

    @Test
    fun `outdenting places the row right after its old parent`() {
        val viewModel = viewModel()
        viewModel.select(2, 0)
        viewModel.outdent()
        assertEquals(listOf("PATCH 2 under null at 1"), repository.calls)
        assertEquals(listOf("Groceries", "  Eggs", "Milk", "Dentist"), viewModel.outline())
    }

    @Test
    fun `tapping another row's bullet folds it without pulling the cursor and keyboard away from the row being typed in`() {
        val viewModel = viewModel()
        viewModel.select(4, 3)

        viewModel.toggleCollapsed(1)

        assertEquals(listOf("PATCH 1 collapsed true"), repository.calls)
        assertEquals(listOf("Groceries", "Dentist"), viewModel.outline())
        assertEquals(4L, viewModel.state.value.editing)
        assertNull(viewModel.state.value.caret)

        viewModel.undo()

        assertEquals(listOf("PATCH 1 collapsed true", "PATCH 1 collapsed false"), repository.calls)
        assertEquals(original, viewModel.outline())
        assertEquals(Caret(4, 3), viewModel.state.value.caret)
    }

    @Test
    fun `folding away the row being typed in saves its text first so nothing typed is lost`() {
        val viewModel = viewModel()
        viewModel.select(2, 4)
        viewModel.setTitle(2, "Oat milk")

        viewModel.toggleCollapsed(1)

        assertEquals(
            listOf("PATCH 2 title \"Oat milk\"", "PATCH 1 collapsed true"),
            repository.calls,
        )
        assertEquals(listOf("Groceries", "Dentist"), viewModel.outline())
        assertNull(viewModel.state.value.editing)
    }

    @Test
    fun `a completed row is struck through at once and hidden with its subtree when completed rows are hidden`() {
        val viewModel = viewModel()
        repository.gate = CompletableDeferred()
        viewModel.select(1, 0)
        viewModel.toggleCompleted()
        viewModel.confirmComplete()
        assertEquals(listOf("PATCH 1 completed true"), repository.calls)
        val rows = viewModel.state.value.rows
        assertEquals(listOf(true, true, true, false), rows.map { it.completed })
        repository.gate!!.complete(Unit)

        viewModel.toggleShowCompleted()

        assertEquals(listOf("Dentist"), viewModel.outline())
    }

    @Test
    fun `marking a todo done while todos under it are open asks first and changes nothing until confirmed`() {
        val viewModel = viewModel()
        viewModel.select(1, 3)
        viewModel.toggleCompleted()
        viewModel.blur(1)
        assertEquals(Caret(1, 3), viewModel.state.value.completing)
        assertEquals(emptyList<String>(), repository.calls)
        assertTrue(viewModel.state.value.rows.none { it.completed })

        viewModel.confirmComplete()

        assertEquals(listOf("PATCH 1 completed true"), repository.calls)
        assertEquals(
            listOf(true, true, true, false),
            viewModel.state.value.rows.map { it.completed },
        )
        assertEquals(Caret(1, 3), viewModel.state.value.caret)
        assertNull(viewModel.state.value.completing)
    }

    @Test
    fun `the todos completed here along with their parent are what the server completes, so returning to the app keeps Undo`() {
        val viewModel = viewModel()
        viewModel.select(1, 3)
        viewModel.toggleCompleted()
        viewModel.confirmComplete()

        viewModel.onForeground()

        assertEquals(listOf("PATCH 1 completed true", "GET", "GET icons"), repository.calls)
        assertEquals(
            listOf(true, true, true, false),
            viewModel.state.value.rows.map { it.completed },
        )
        assertTrue(viewModel.state.value.canUndo)
    }

    @Test
    fun `todos folded away under a todo still count, so completing it never finishes work out of sight without asking`() {
        repository.todos = listOf(groceries.copy(collapsed = true), milk, eggs, dentist)
        val viewModel = viewModel()
        viewModel.select(1, 0)

        viewModel.toggleCompleted()

        assertEquals(Caret(1, 0), viewModel.state.value.completing)
        assertEquals(emptyList<String>(), repository.calls)
    }

    @Test
    fun `a todo with nothing open under it is marked done at once, and reopening one never asks`() {
        val done = "2026-11-13 09:00:00"
        repository.todos =
            listOf(groceries, milk.copy(completedAt = done), eggs.copy(completedAt = done), dentist)
        val viewModel = viewModel()
        viewModel.select(1, 0)
        viewModel.toggleCompleted()
        assertNull(viewModel.state.value.completing)
        viewModel.toggleCompleted()
        assertNull(viewModel.state.value.completing)
        viewModel.select(4, 0)
        viewModel.toggleCompleted()
        assertNull(viewModel.state.value.completing)

        assertEquals(
            listOf("PATCH 1 completed true", "PATCH 1 completed false", "PATCH 4 completed true"),
            repository.calls,
        )
        assertEquals(
            listOf(false, true, true, true),
            viewModel.state.value.rows.map { it.completed },
        )
    }

    @Test
    fun `cancelling the question leaves every todo open and returns the cursor to where it was in the row`() {
        val viewModel = viewModel()
        viewModel.select(1, 3)
        viewModel.toggleCompleted()
        viewModel.blur(1)

        viewModel.cancelComplete()

        assertEquals(emptyList<String>(), repository.calls)
        assertTrue(viewModel.state.value.rows.none { it.completed })
        assertEquals(Caret(1, 3), viewModel.state.value.caret)
        assertNull(viewModel.state.value.completing)
        assertFalse(viewModel.state.value.canUndo)
    }

    @Test
    fun `undoing a confirmed completion reopens only the todos it completed, here and on the server`() {
        repository.todos =
            listOf(groceries, milk, eggs.copy(completedAt = "2026-11-12 18:00:00"), dentist)
        val viewModel = viewModel()
        viewModel.select(1, 3)
        viewModel.toggleCompleted()
        viewModel.confirmComplete()

        viewModel.undo()

        assertEquals(
            listOf("PATCH 1 completed true", "PATCH 1 completed false", "PATCH 2 completed false"),
            repository.calls,
        )
        assertEquals(
            listOf(false, false, true, false),
            viewModel.state.value.rows.map { it.completed },
        )
        assertEquals(listOf(3L), repository.todos.filter { it.completed }.map { it.id })
        assertEquals(Caret(1, 3), viewModel.state.value.caret)
    }

    @Test
    fun `completing rows one after another while completed rows are hidden keeps the cursor and toolbar on the next row`() {
        val viewModel = viewModel()
        viewModel.toggleShowCompleted()
        viewModel.select(2, 2)

        viewModel.toggleCompleted()

        assertEquals(listOf("Groceries", "  Eggs", "Dentist"), viewModel.outline())
        assertEquals(3L, viewModel.state.value.editing)
        assertEquals(Caret(3, 4), viewModel.state.value.caret)

        viewModel.toggleCompleted()

        assertEquals(listOf("PATCH 2 completed true", "PATCH 3 completed true"), repository.calls)
        assertEquals(listOf("Groceries", "Dentist"), viewModel.outline())
        assertEquals(4L, viewModel.state.value.editing)
        assertEquals(Caret(4, 7), viewModel.state.value.caret)
    }

    @Test
    fun `marking a todo done offers Undo under its title, so a todo that vanished from a list hiding completed rows is named and comes back at once`() {
        val viewModel = viewModel()
        viewModel.toggleShowCompleted()
        viewModel.select(4, 0)
        viewModel.toggleCompleted()
        assertEquals(listOf("Groceries", "  Milk", "  Eggs"), viewModel.outline())
        val notice = viewModel.state.value.notice!!
        assertEquals("Dentist", notice.text)

        viewModel.noticeShown(notice.id)
        notice.undo!!.invoke()

        assertEquals(original, viewModel.outline())
        assertEquals(Caret(4, 0), viewModel.state.value.caret)
        assertEquals(listOf("PATCH 4 completed true", "PATCH 4 completed false"), repository.calls)
    }

    @Test
    fun `Undo offered after answering the question reopens only the todos that completion took along`() {
        repository.todos =
            listOf(groceries, milk, eggs.copy(completedAt = "2026-11-12 18:00:00"), dentist)
        val viewModel = viewModel()
        viewModel.select(1, 3)
        viewModel.toggleCompleted()
        viewModel.confirmComplete()

        viewModel.state.value.notice!!.undo!!.invoke()

        assertEquals(
            listOf("PATCH 1 completed true", "PATCH 1 completed false", "PATCH 2 completed false"),
            repository.calls,
        )
        assertEquals(listOf(3L), repository.todos.filter { it.completed }.map { it.id })
    }

    @Test
    fun `the Undo offer goes away with the next edit, so it can never take back something other than the completion`() {
        val viewModel = viewModel()
        viewModel.select(4, 0)
        viewModel.toggleCompleted()
        assertNotNull(viewModel.state.value.notice?.undo)

        viewModel.setTitle(1, "Shopping")

        assertNull(viewModel.state.value.notice)
    }

    @Test
    fun `Undo in the toolbar takes the offer away too, since the completion it offered to undo is already undone`() {
        val viewModel = viewModel()
        viewModel.select(4, 0)
        viewModel.toggleCompleted()

        viewModel.undo()

        assertNull(viewModel.state.value.notice)
        assertEquals(listOf("PATCH 4 completed true", "PATCH 4 completed false"), repository.calls)
    }

    @Test
    fun `reopening a todo offers no Undo, and neither does finishing one from its log, which has its own Reopen`() {
        val viewModel = viewModel()
        viewModel.select(4, 0)
        viewModel.toggleCompleted()
        viewModel.toggleCompleted()
        assertNull(viewModel.state.value.notice)

        viewModel.openComments(4)
        viewModel.finishTodo()

        assertTrue(viewModel.state.value.outline[4]!!.completed)
        assertNull(viewModel.state.value.notice)
    }

    @Test
    fun `the Undo offer outlives a refresh that changes nothing but not a change from another device, which clears Undo`() {
        val viewModel = viewModel()
        viewModel.select(4, 0)
        viewModel.toggleCompleted()
        viewModel.onForeground()
        assertNotNull(viewModel.state.value.notice?.undo)
        repository.todos =
            repository.todos.map { if (it.id == 1L) it.copy(title = "Shopping") else it }

        viewModel.onForeground()

        assertNull(viewModel.state.value.notice)
        assertFalse(viewModel.state.value.canUndo)
    }

    @Test
    fun `hidden completed rows stay hidden when the app is closed and opened again`() {
        repository.todos = listOf(groceries, milk, eggs, dentist.copy(completedAt = "2026-10-26"))
        viewModel().toggleShowCompleted()

        assertEquals(listOf("Groceries", "  Milk", "  Eggs"), viewModel().outline())
    }

    @Test
    fun `hidden completed rows stay hidden after signing out and back in`() {
        repository.todos = listOf(groceries, milk, eggs, dentist.copy(completedAt = "2026-10-26"))
        val viewModel = viewModel()
        viewModel.toggleShowCompleted()

        viewModel.signOut()
        viewModel.connect()

        assertEquals(listOf("Groceries", "  Milk", "  Eggs"), viewModel.outline())
    }

    @Test
    fun `hidden completed rows stay hidden after an expired login is renewed`() {
        repository.todos = listOf(groceries, milk, eggs, dentist.copy(completedAt = "2026-10-26"))
        val viewModel = viewModel()
        viewModel.toggleShowCompleted()
        repository.failure = ApiException.NotSignedIn()
        viewModel.select(2, 0)
        viewModel.toggleCompleted()

        viewModel.connect()

        assertEquals(listOf("Groceries", "  Milk", "  Eggs"), viewModel.outline())
    }

    @Test
    fun `choosing an appearance switches the app to it at once and is still chosen when the app is opened again`() {
        val applied = mutableListOf<Appearance>()
        val viewModel =
            TodoViewModel(::backendAt, settings, cache, applyAppearance = { applied += it })

        viewModel.setAppearance(Appearance.Dark)

        assertEquals(listOf(Appearance.Dark), applied)
        assertEquals(Appearance.Dark, viewModel.state.value.appearance)
        assertEquals(Appearance.Dark, viewModel().state.value.appearance)
    }

    @Test
    fun `the chosen appearance stays chosen after signing out, an expired sign-in or changing the server, since signing in again does not read it back`() {
        val viewModel = viewModel()
        viewModel.setAppearance(Appearance.Dark)

        viewModel.signOut()
        assertEquals(Appearance.Dark, viewModel.state.value.appearance)

        viewModel.connect()
        repository.failure = ApiException.NotSignedIn()
        viewModel.select(2, 0)
        viewModel.toggleCompleted()
        assertEquals(AuthState.SignedOut, viewModel.state.value.auth)
        assertEquals(Appearance.Dark, viewModel.state.value.appearance)

        viewModel.changeServer()
        assertEquals(Appearance.Dark, viewModel.state.value.appearance)
    }

    @Test
    fun `opening the app leaves the saved appearance to Android, so the screen is not rebuilt on every launch`() {
        settings.appearance = Appearance.Dark
        val applied = mutableListOf<Appearance>()

        val state =
            TodoViewModel(::backendAt, settings, cache, applyAppearance = { applied += it })
                .state
                .value

        assertEquals(Appearance.Dark, state.appearance)
        assertEquals(emptyList<Appearance>(), applied)
    }

    @Test
    fun `Backspace at the start of a row merges it into the row above and keeps the cursor at the seam`() {
        val viewModel = viewModel()
        assertTrue(viewModel.deleteBackward(3))
        assertEquals(listOf("PATCH 2 title \"MilkEggs\"", "DELETE 3"), repository.calls)
        assertEquals(listOf("Groceries", "  MilkEggs", "Dentist"), viewModel.outline())
        assertEquals(Caret(2, 4), viewModel.state.value.caret)
    }

    @Test
    fun `a toolbar action after a merge keeps the cursor at the seam instead of where it was before`() {
        val viewModel = viewModel()
        viewModel.select(3, 0)
        viewModel.deleteBackward(3)
        viewModel.toggleCompleted()
        assertEquals(Caret(2, 4), viewModel.state.value.caret)
    }

    @Test
    fun `Backspace in an empty row deletes it and puts the cursor at the end of the row above`() {
        val viewModel = viewModel()
        viewModel.enter(2, 4)
        assertTrue(viewModel.deleteBackward(viewModel.caretKey()))
        assertEquals(listOf("POST \"\" under 1 at 1", "DELETE 100"), repository.calls)
        assertEquals(original, viewModel.outline())
        assertEquals(Caret(2, 4), viewModel.state.value.caret)
    }

    @Test
    fun `Backspace that cannot merge leaves the outline alone so the keyboard handles the key`() {
        val viewModel = viewModel()
        assertFalse(viewModel.deleteBackward(1))
        assertFalse(viewModel.deleteBackward(4))
        assertEquals(emptyList<String>(), repository.calls)
        assertEquals(original, viewModel.outline())
    }

    @Test
    fun `the Delete button asks first and deletes nothing until the user confirms`() {
        val viewModel = viewModel()
        viewModel.select(4, 3)
        viewModel.startDelete()
        viewModel.blur(4)
        assertEquals(emptyList<String>(), repository.calls)
        assertEquals(original, viewModel.outline())

        viewModel.confirmDelete()

        assertEquals(listOf("DELETE 4"), repository.calls)
        assertEquals(listOf("Groceries", "  Milk", "  Eggs"), viewModel.outline())
        assertEquals(Caret(3, 4), viewModel.state.value.caret)
        assertNull(viewModel.state.value.deleting)
    }

    @Test
    fun `cancelling a delete keeps the row and returns the cursor to where it was in the row`() {
        val viewModel = viewModel()
        viewModel.select(4, 3)
        viewModel.startDelete()
        viewModel.blur(4)
        viewModel.cancelDelete()
        assertEquals(emptyList<String>(), repository.calls)
        assertEquals(original, viewModel.outline())
        assertEquals(Caret(4, 3), viewModel.state.value.caret)
        assertNull(viewModel.state.value.deleting)
    }

    @Test
    fun `undoing a delete restores the same todo where it was, so its id and comments come back with it`() {
        val viewModel = viewModel()
        viewModel.select(4, 3)
        viewModel.startDelete()
        viewModel.confirmDelete()
        viewModel.undo()
        assertEquals(listOf("DELETE 4", "RESTORE 4 under null at 1"), repository.calls)
        assertEquals(original, viewModel.outline())
        assertEquals(Caret(4, 3), viewModel.state.value.caret)
    }

    @Test
    fun `deleting a row with todos under it removes them all in one request that asks the server for the subtree`() {
        val viewModel = viewModel()
        viewModel.select(1, 0)
        viewModel.startDelete()
        viewModel.confirmDelete()
        assertEquals(listOf("DELETE 1 with its subtree"), repository.calls)
        assertEquals(listOf("Dentist"), viewModel.outline())
        assertEquals(Caret(4, 7), viewModel.state.value.caret)
    }

    @Test
    fun `undoing a delete brings back the todos under it too in one restore, since the server keeps the subtree together`() {
        val viewModel = viewModel()
        viewModel.select(1, 3)
        viewModel.startDelete()
        viewModel.confirmDelete()

        viewModel.undo()

        assertEquals(
            listOf("DELETE 1 with its subtree", "RESTORE 1 under null at 0"),
            repository.calls,
        )
        assertEquals(original, viewModel.outline())
        assertEquals(Caret(1, 3), viewModel.state.value.caret)
    }

    @Test
    fun `choosing an icon shows it at once, sends only the icon and keeps it on the phone`() {
        val viewModel = viewModel()
        viewModel.openIconPicker(4)

        assertTrue(viewModel.setIcon(TOOTH))

        assertEquals(listOf("PATCH 4 icon \"$TOOTH\""), repository.calls)
        assertEquals(TOOTH, viewModel.icon(4))
        assertEquals(TOOTH, cache.outline!![4]!!.icon)
        assertNull(viewModel.state.value.choosingIcon)
    }

    @Test
    fun `the icon picker opened from the row being typed in puts the cursor back where it was after a pick, a removal or closing it, so typing goes on`() {
        val viewModel = viewModel()
        val returned = mutableListOf<Caret?>()
        val actions =
            listOf(
                { viewModel.setIcon(TOOTH) },
                { viewModel.setIcon(null) },
                viewModel::closeIconPicker,
            )
        for (action in actions) {
            viewModel.select(4, 3)
            viewModel.openIconPicker(4)
            viewModel.blur(4)
            action()
            returned += viewModel.state.value.caret
            viewModel.state.value.caret?.let(viewModel::caretShown)
        }

        assertEquals(List(3) { Caret(4, 3) }, returned)
        assertEquals(listOf("PATCH 4 icon \"$TOOTH\"", "PATCH 4 icon null"), repository.calls)
    }

    @Test
    fun `the icon picker opened while just browsing leaves every title unfocused after a pick, a removal or closing it, so the keyboard does not pop up`() {
        val viewModel = viewModel()
        val focus = mutableListOf<Pair<Caret?, Long?>>()
        val actions =
            listOf(
                { viewModel.setIcon(TOOTH) },
                { viewModel.setIcon(null) },
                viewModel::closeIconPicker,
            )
        for (action in actions) {
            viewModel.openIconPicker(4)
            action()
            focus += viewModel.state.value.caret to viewModel.state.value.editing
        }

        assertEquals(List(3) { null to null }, focus)
        assertEquals(listOf("PATCH 4 icon \"$TOOTH\"", "PATCH 4 icon null"), repository.calls)
    }

    @Test
    fun `text typed before choosing an icon is saved first, so the server applies the edits in the order made`() {
        val viewModel = viewModel()
        viewModel.select(4, 7)
        viewModel.setTitle(4, "Dentist 9am")
        viewModel.openIconPicker(4)

        viewModel.setIcon(TOOTH)

        assertEquals(
            listOf("PATCH 4 title \"Dentist 9am\"", "PATCH 4 icon \"$TOOTH\""),
            repository.calls,
        )
    }

    @Test
    fun `undoing the first icon of a row removes it on the server too, so the row is left as it was`() {
        val viewModel = viewModel()
        viewModel.openIconPicker(2)
        viewModel.setIcon(MILK)

        viewModel.undo()

        assertEquals(listOf("PATCH 2 icon \"$MILK\"", "PATCH 2 icon null"), repository.calls)
        assertNull(viewModel.icon(2))
        assertFalse(viewModel.state.value.canUndo)
    }

    @Test
    fun `changing and removing an icon are one Undo step each, and each Undo puts back the icon from before it`() {
        repository.todos = listOf(groceries, milk, eggs, dentist.copy(icon = TOOTH))
        val viewModel = viewModel()
        viewModel.openIconPicker(4)
        viewModel.setIcon(CALENDAR)
        viewModel.openIconPicker(4)
        viewModel.setIcon(null)

        viewModel.undo()
        assertEquals(CALENDAR, viewModel.icon(4))
        viewModel.undo()
        assertEquals(TOOTH, viewModel.icon(4))

        assertFalse(viewModel.state.value.canUndo)
        assertEquals(
            listOf(
                "PATCH 4 icon \"$CALENDAR\"",
                "PATCH 4 icon null",
                "PATCH 4 icon \"$CALENDAR\"",
                "PATCH 4 icon \"$TOOTH\"",
            ),
            repository.calls,
        )
    }

    @Test
    fun `choosing the icon the row already has sends nothing and adds no Undo step`() {
        repository.todos = listOf(groceries, milk, eggs, dentist.copy(icon = TOOTH))
        val viewModel = viewModel()
        viewModel.openIconPicker(4)

        assertTrue(viewModel.setIcon(TOOTH))

        assertEquals(emptyList<String>(), repository.calls)
        assertFalse(viewModel.state.value.canUndo)
        assertNull(viewModel.state.value.choosingIcon)
    }

    @Test
    fun `an Other entry that is not one emoji is refused without sending anything, and the picker stays open to correct it`() {
        val viewModel = viewModel()
        viewModel.openIconPicker(4)

        assertFalse(viewModel.setIcon("tooth"))
        assertFalse(viewModel.setIcon("$TOOTH$TOOTH"))
        assertFalse(viewModel.setIcon(" "))

        assertEquals(emptyList<String>(), repository.calls)
        assertEquals(ChoosingIcon(4, null), viewModel.state.value.choosingIcon)
    }

    @Test
    fun `an Other entry pasted with spaces around it is trimmed, so an emoji copied with a trailing space still applies`() {
        val viewModel = viewModel()
        viewModel.openIconPicker(4)

        assertTrue(viewModel.setIcon(" $TOOTH\n"))

        assertEquals(listOf("PATCH 4 icon \"$TOOTH\""), repository.calls)
    }

    @Test
    fun `Backspace at the start of a row with an icon, empty or not, leaves the outline alone so the keyboard handles the key`() {
        repository.todos =
            listOf(groceries, milk, eggs.copy(icon = EGG), Todo(5, 1, 2, "", icon = EGG), dentist)
        val viewModel = viewModel()

        assertFalse(viewModel.deleteBackward(3))
        assertFalse(viewModel.deleteBackward(5))

        assertEquals(emptyList<String>(), repository.calls)
        assertEquals(listOf("Groceries", "  Milk", "  Eggs", "  ", "Dentist"), viewModel.outline())
    }

    @Test
    fun `undoing the delete of a row with an icon brings the icon back with it, as the server's restore does`() {
        repository.todos = listOf(groceries, milk, eggs, dentist.copy(icon = TOOTH))
        val viewModel = viewModel()
        viewModel.select(4, 3)
        viewModel.startDelete()
        viewModel.confirmDelete()

        viewModel.undo()

        assertEquals(listOf("DELETE 4", "RESTORE 4 under null at 1"), repository.calls)
        assertEquals(TOOTH, viewModel.icon(4))
    }

    @Test
    fun `an icon the server refuses is reported and the outline is reloaded, so the row never shows an icon that was not saved`() {
        val viewModel = viewModel()
        repository.failure = ApiException.Invalid(mapOf("icon" to "Enter one emoji"))
        viewModel.openIconPicker(4)

        viewModel.setIcon(TOOTH)

        assertEquals(listOf("PATCH 4 icon \"$TOOTH\"", "GET", "GET icons"), repository.calls)
        assertNull(viewModel.icon(4))
        assertNotNull(viewModel.state.value.notice)
    }

    @Test
    fun `the icon picker closes when its todo is gone after a reload, so it never sets an icon on a todo that no longer exists`() {
        val viewModel = viewModel()
        viewModel.openIconPicker(4)
        repository.todos = listOf(groceries, milk, eggs)

        viewModel.onForeground()

        assertNull(viewModel.state.value.choosingIcon)
    }

    @Test
    fun `an icon changed elsewhere ends what Undo can reverse on returning to the app, so Undo never overwrites it`() {
        val viewModel = viewModel()
        viewModel.select(4, 0)
        viewModel.indent()
        repository.todos =
            listOf(
                groceries,
                milk.copy(icon = MILK),
                eggs,
                dentist.copy(parentId = 1, position = 2),
            )

        viewModel.onForeground()

        assertFalse(viewModel.state.value.canUndo)
        assertEquals(MILK, viewModel.icon(2))
    }

    private val cat = imageIcon("000000000001", "Mike")
    private val crest = imageIcon("000000000002", "Crest")
    private val catImage = byteArrayOf(0x52, 0x49, 0x46, 0x46, 1)
    private val crestImage = byteArrayOf(0x52, 0x49, 0x46, 0x46, 2)

    private fun withImages() {
        repository.icons = listOf(cat, crest)
        repository.iconImages[cat.url] = catImage
        repository.iconImages[crest.url] = crestImage
    }

    private fun TodoViewModel.view(): IconView = state.value.choosingIcon!!.view

    @Test
    fun `the member's images load with the todos and are downloaded once, so rows and the picker can draw them without asking again`() {
        withImages()

        val viewModel = TodoViewModel(::backendAt, settings, cache)

        val state = viewModel.state.value
        assertEquals(listOf(cat, crest), state.icons.list)
        assertArrayEquals(catImage, state.icons.images[cat.id])
        assertArrayEquals(crestImage, state.icons.images[crest.id])
        assertEquals(
            listOf("GET ${cat.url}", "GET ${crest.url}"),
            repository.calls.filter { it.startsWith("GET /api/v1/icons/") },
        )

        repository.calls.clear()
        viewModel.refresh()

        assertEquals(listOf("GET", "GET icons"), repository.calls)
    }

    @Test
    fun `refreshing the todos fetches the image list again, so an image added on another device shows up and one deleted there goes`() {
        repository.icons = listOf(cat)
        repository.iconImages[cat.url] = catImage
        val viewModel = viewModel()
        repository.icons = listOf(crest)
        repository.iconImages[crest.url] = crestImage

        viewModel.refresh()

        assertEquals(listOf("GET", "GET icons", "GET ${crest.url}"), repository.calls)
        assertEquals(listOf(crest), viewModel.state.value.icons.list)
        assertEquals(setOf(crest.id), viewModel.state.value.icons.images.keys)
        assertEquals(setOf(crest.id), cache.icons!!.images.keys)
    }

    @Test
    fun `a server set up here fetches the image list after the todos it was checked with, so My icons is not empty on the first launch`() {
        withImages()
        settings.baseUrl = null
        val viewModel = viewModel()

        viewModel.setServer("nestodo.example.com")

        assertEquals(listOf(cat, crest), viewModel.state.value.icons.list)
    }

    @Test
    fun `an image list that fails to load leaves the outline working without a message, so a server without images still opens`() {
        repository.iconsFailure = ApiException.Server(404)

        val state = viewModel().state.value

        assertTrue(state.loaded)
        assertEquals(original, state.rows.map { "  ".repeat(it.depth) + it.title })
        assertEquals(emptyList<Any>(), state.icons.list)
        assertNull(state.notice)
    }

    @Test
    fun `an expired sign-in found while loading the images returns to the login screen, so the app does not act signed in on a session that is gone`() {
        repository.iconsFailure = ApiException.NotSignedIn()

        val state = viewModel().state.value

        assertEquals(AuthState.SignedOut, state.auth)
    }

    @Test
    fun `the images are kept on the phone with the todos, so the next launch draws them before the server answers`() {
        withImages()
        viewModel()
        backend.connectGate = CompletableDeferred()

        val reopened = viewModel()

        assertEquals(listOf(cat, crest), reopened.state.value.icons.list)
        assertArrayEquals(catImage, reopened.state.value.icons.images[cat.id])
        assertFalse(reopened.state.value.loaded)
    }

    @Test
    fun `signing out removes the saved images from the phone, so whoever opens the app next never sees them`() {
        withImages()
        val viewModel = viewModel()
        assertNotNull(cache.icons)

        viewModel.signOut()

        assertNull(cache.icons)
        assertTrue(viewModel.state.value.icons.list.isEmpty())
    }

    @Test
    fun `choosing an image applies it like an emoji, sending only the icon as one Undo step`() {
        withImages()
        val viewModel = viewModel()
        viewModel.openIconPicker(4)

        assertTrue(viewModel.setIcon(cat.value))
        viewModel.undo()

        assertEquals(
            listOf("PATCH 4 icon \"${cat.value}\"", "PATCH 4 icon null"),
            repository.calls,
        )
        assertNull(viewModel.icon(4))
        assertNull(viewModel.state.value.choosingIcon)
    }

    @Test
    fun `an image that is not in the member's list is refused without sending, so the server is never asked for an icon it would reject`() {
        withImages()
        val viewModel = viewModel()
        viewModel.openIconPicker(4)

        assertFalse(viewModel.setIcon(imageIcon("000000000009", "Gone").value))

        assertEquals(emptyList<String>(), repository.calls)
        assertNotNull(viewModel.state.value.choosingIcon)
    }

    @Test
    fun `adding an image uploads it and puts it on the row as one Undo step, and Undo leaves the image in My icons`() {
        val viewModel = viewModel()
        viewModel.openIconPicker(4)
        viewModel.startAddingIcon(catImage, "Mike.jpg")
        assertEquals("Mike", (viewModel.view() as IconView.Adding).name)

        assertTrue(viewModel.addIcon(" Mike "))

        val added = repository.icons.single()
        assertEquals(
            listOf("POST icon \"Mike\"", "PATCH 4 icon \"${added.value}\""),
            repository.calls,
        )
        assertNull(viewModel.state.value.choosingIcon)
        assertEquals(added.value, viewModel.icon(4))
        assertArrayEquals(catImage, viewModel.state.value.icons.images[added.id])

        viewModel.undo()

        assertNull(viewModel.icon(4))
        assertEquals(listOf(added), viewModel.state.value.icons.list)
        assertFalse(viewModel.state.value.canUndo)
        assertEquals("PATCH 4 icon null", repository.calls.last())
    }

    @Test
    fun `an image added from the row being typed in puts the cursor back where it was, so typing goes on`() {
        val viewModel = viewModel()
        viewModel.select(4, 3)
        viewModel.openIconPicker(4)
        viewModel.blur(4)
        viewModel.startAddingIcon(catImage, "Mike.jpg")

        viewModel.addIcon("Mike")

        assertEquals(Caret(4, 3), viewModel.state.value.caret)
    }

    @Test
    fun `an empty name is refused without sending anything, so the Add view stays open to correct it`() {
        val viewModel = viewModel()
        viewModel.openIconPicker(4)
        viewModel.startAddingIcon(catImage, ".png")

        assertFalse(viewModel.addIcon("  "))

        assertEquals(emptyList<String>(), repository.calls)
        assertTrue(viewModel.view() is IconView.Adding)
    }

    @Test
    fun `an image the server refuses keeps the Add view open with the server's message, so the member learns about the limit`() {
        val viewModel = viewModel()
        viewModel.openIconPicker(4)
        viewModel.startAddingIcon(catImage, "Mike.jpg")
        repository.failure = ApiException.Server(409, "You can add up to 50 images")

        viewModel.addIcon("Mike")

        val view = viewModel.view() as IconView.Adding
        assertEquals("You can add up to 50 images", view.problem)
        assertFalse(view.sending)
        assertEquals(listOf("POST icon \"Mike\""), repository.calls)
        assertNull(viewModel.icon(4))
        assertNull(viewModel.state.value.notice)
    }

    @Test
    fun `an upload that fails without a message from the server says it could not be added, so the member can try again`() {
        val viewModel = viewModel()
        viewModel.openIconPicker(4)
        viewModel.startAddingIcon(catImage, "Mike.jpg")
        repository.failure = IOException("offline")

        viewModel.addIcon("Mike")

        assertEquals("Could not add the image.", (viewModel.view() as IconView.Adding).problem)
    }

    @Test
    fun `closing the picker while an image uploads keeps the image but leaves the row alone, since closing means no change`() {
        val viewModel = viewModel()
        viewModel.openIconPicker(4)
        viewModel.startAddingIcon(catImage, "Mike.jpg")
        repository.gate = CompletableDeferred()
        viewModel.addIcon("Mike")

        viewModel.closeIconPicker()
        repository.gate!!.complete(Unit)

        assertEquals(listOf("POST icon \"Mike\""), repository.calls)
        assertNull(viewModel.icon(4))
        assertEquals(repository.icons, viewModel.state.value.icons.list)
    }

    @Test
    fun `going Back while an image uploads keeps the image but leaves the row alone, since Back gives up Add and use`() {
        val viewModel = viewModel()
        viewModel.openIconPicker(4)
        viewModel.startAddingIcon(catImage, "Mike.jpg")
        repository.gate = CompletableDeferred()
        viewModel.addIcon("Mike")

        viewModel.backInIconPicker()
        repository.gate!!.complete(Unit)

        assertEquals(listOf("POST icon \"Mike\""), repository.calls)
        assertNull(viewModel.icon(4))
        assertEquals(IconView.Grid(), viewModel.view())
        assertEquals(repository.icons, viewModel.state.value.icons.list)
    }

    @Test
    fun `renaming an image sends only the new name and returns to the grid, so the tile is labelled with it`() {
        withImages()
        val viewModel = viewModel()
        viewModel.openIconPicker(4)
        viewModel.editIcon(cat.id)

        assertTrue(viewModel.renameIcon(" Tama "))

        assertEquals(listOf("PATCH icon ${cat.id} \"Tama\""), repository.calls)
        assertEquals("Tama", viewModel.state.value.icons[cat.id]!!.name)
        assertEquals(IconView.Grid(), viewModel.view())
    }

    @Test
    fun `a rename the server refuses stays in the Edit view with its message, so the name can be corrected`() {
        withImages()
        val viewModel = viewModel()
        viewModel.openIconPicker(4)
        viewModel.editIcon(cat.id)
        repository.failure =
            ApiException.Invalid(
                mapOf("name" to "The name must be 30 characters or fewer"),
                "Validation failed",
            )

        viewModel.renameIcon("Tama")

        val view = viewModel.view() as IconView.Editing
        assertEquals("The name must be 30 characters or fewer", view.problem)
        assertEquals("Mike", viewModel.state.value.icons[cat.id]!!.name)
    }

    @Test
    fun `deleting an image clears it from the rows without sending a PATCH and ends Undo, because the server already cleared them and an older step would try to put it back`() {
        withImages()
        repository.todos = listOf(groceries, milk.copy(icon = cat.value), eggs, dentist)
        val viewModel = viewModel()
        viewModel.openIconPicker(4)
        viewModel.setIcon(cat.value)
        viewModel.openIconPicker(4)
        viewModel.editIcon(cat.id)
        viewModel.startDeleteIcon()
        assertEquals(IconView.Deleting(cat), viewModel.view())

        viewModel.deleteIcon()

        assertEquals(
            listOf("PATCH 4 icon \"${cat.value}\"", "DELETE icon ${cat.id}"),
            repository.calls,
        )
        assertNull(viewModel.icon(2))
        assertNull(viewModel.icon(4))
        assertFalse(viewModel.state.value.canUndo)
        assertEquals(listOf(crest), viewModel.state.value.icons.list)
        assertEquals(setOf(crest.id), viewModel.state.value.icons.images.keys)
        assertEquals(IconView.Grid(), viewModel.view())

        viewModel.undo()

        assertEquals(2, repository.calls.size)
        assertNull(cache.outline!![2]!!.icon)
    }

    @Test
    fun `an image already deleted on another device counts as deleted, so it does not stay in My icons with an error`() {
        withImages()
        val viewModel = viewModel()
        repository.icons = listOf(crest)
        viewModel.openIconPicker(4)
        viewModel.editIcon(cat.id)
        viewModel.startDeleteIcon()

        viewModel.deleteIcon()

        assertEquals(listOf(crest), viewModel.state.value.icons.list)
        assertEquals(IconView.Grid(), viewModel.view())
    }

    @Test
    fun `a delete that fails stays on the confirmation with a message and changes nothing, so the member can try again`() {
        withImages()
        repository.todos = listOf(groceries, milk.copy(icon = cat.value), eggs, dentist)
        val viewModel = viewModel()
        viewModel.openIconPicker(4)
        viewModel.editIcon(cat.id)
        viewModel.startDeleteIcon()
        repository.failure = IOException("offline")

        viewModel.deleteIcon()

        assertEquals(
            IconView.Deleting(cat, problem = "Could not delete the image."),
            viewModel.view(),
        )
        assertEquals(cat.value, viewModel.icon(2))
        assertEquals(listOf(cat, crest), viewModel.state.value.icons.list)
    }

    @Test
    fun `Back from the delete confirmation returns to editing that image and Back from there to the grid, so nothing is lost by looking`() {
        withImages()
        val viewModel = viewModel()
        viewModel.openIconPicker(4)
        viewModel.editIcon(cat.id)
        viewModel.startDeleteIcon()

        viewModel.backInIconPicker()
        assertEquals(IconView.Editing(cat), viewModel.view())
        viewModel.backInIconPicker()
        assertEquals(IconView.Grid(), viewModel.view())

        assertEquals(emptyList<String>(), repository.calls)
    }

    @Test
    fun `undo reverses structural edits newest first by sending the inverse changes`() {
        val viewModel = viewModel()
        viewModel.select(4, 0)
        viewModel.indent()
        viewModel.moveUp()
        assertTrue(viewModel.state.value.canUndo)

        viewModel.undo()
        viewModel.undo()

        assertEquals(
            listOf(
                "PATCH 4 under 1 at 2",
                "PATCH 4 under 1 at 1",
                "PATCH 4 under 1 at 2",
                "PATCH 4 under null at 1",
            ),
            repository.calls,
        )
        assertEquals(original, viewModel.outline())
        assertFalse(viewModel.state.value.canUndo)
    }

    @Test
    fun `Undo takes back a burst of typing with pauses of up to a second in one step, and the next burst after a longer pause in another`() {
        val viewModel = viewModel()
        viewModel.select(4, 7)
        viewModel.setTitle(4, "Dentist ")
        dispatcher.scheduler.advanceTimeBy(1_000)
        viewModel.setTitle(4, "Dentist at")
        dispatcher.scheduler.advanceTimeBy(1_000)
        viewModel.setTitle(4, "Dentist at 9")
        dispatcher.scheduler.advanceTimeBy(1_001)
        viewModel.setTitle(4, "Dentist at 9am")

        viewModel.undo()
        assertEquals("Dentist at 9", viewModel.outline().last())
        assertEquals(Caret(4, 12), viewModel.state.value.caret)
        viewModel.undo()
        assertEquals(original, viewModel.outline())
        assertEquals(Caret(4, 7), viewModel.state.value.caret)
        assertEquals(
            listOf(
                "PATCH 4 title \"Dentist \"",
                "PATCH 4 title \"Dentist at\"",
                "PATCH 4 title \"Dentist at 9\"",
                "PATCH 4 title \"Dentist at 9\"",
                "PATCH 4 title \"Dentist\"",
            ),
            repository.calls,
        )
    }

    @Test
    fun `an IME conversion stays one Undo step even while the user stops to pick a candidate`() {
        val viewModel = viewModel()
        viewModel.select(4, 7)
        viewModel.setTitle(4, "Dentist はいしゃ", composing = true)
        dispatcher.scheduler.advanceTimeBy(3_000)
        viewModel.setTitle(4, "Dentist 歯医者", composing = true)
        viewModel.setTitle(4, "Dentist 歯医者", composing = false)
        dispatcher.scheduler.advanceTimeBy(2_000)
        viewModel.setTitle(4, "Dentist 歯医者に", composing = true)

        viewModel.undo()
        assertEquals("Dentist 歯医者", viewModel.outline().last())
        viewModel.undo()
        assertEquals(original, viewModel.outline())
    }

    @Test
    fun `leaving the row or making another edit starts a new Undo step, so one Undo never takes back more`() {
        val viewModel = viewModel()
        viewModel.select(4, 7)
        viewModel.setTitle(4, "Dentist!")
        viewModel.blur(4)
        viewModel.select(4, 8)
        viewModel.setTitle(4, "Dentist!!")
        viewModel.indent()
        viewModel.setTitle(4, "Dentist!!!")

        val titles =
            List(4) {
                viewModel.undo()
                viewModel.outline().last().trim()
            }
        assertEquals(listOf("Dentist!!", "Dentist!!", "Dentist!", "Dentist"), titles)
        assertEquals(original, viewModel.outline())
    }

    @Test
    fun `typing right after undoing another edit starts a new Undo step, so one Undo never also takes back what was typed before that edit`() {
        val viewModel = viewModel()
        viewModel.select(4, 7)
        viewModel.setTitle(4, "Dentist!")
        viewModel.indent()
        viewModel.undo()
        viewModel.setTitle(4, "Dentist!!")

        val titles =
            List(2) {
                viewModel.undo()
                viewModel.outline().last()
            }
        assertEquals(listOf("Dentist!", "Dentist"), titles)
        assertEquals(original, viewModel.outline())
    }

    @Test
    fun `undoing typing puts the cursor where the text was typed, not at the end of the title`() {
        val viewModel = viewModel()
        viewModel.select(2, 0)
        viewModel.setTitle(2, "Oat Milk")

        viewModel.undo()

        assertEquals(original, viewModel.outline())
        assertEquals(Caret(2, 0), viewModel.state.value.caret)
    }

    @Test
    fun `undoing an emoji typed before another emoji leaves the cursor outside both, so the next Enter can't split one`() {
        val viewModel = viewModel()
        viewModel.select(4, 0)
        viewModel.setTitle(4, "\uD83D\uDE00Dentist")
        dispatcher.scheduler.advanceTimeBy(1_500)
        viewModel.setTitle(4, "\uD83D\uDC4D\uD83D\uDE00Dentist")

        viewModel.undo()

        assertEquals("\uD83D\uDE00Dentist", viewModel.outline().last())
        assertEquals(Caret(4, 0), viewModel.state.value.caret)
    }

    @Test
    fun `undoing an emoji swapped for another mid-title leaves the cursor after it, so the next Enter can't split one`() {
        repository.todos =
            listOf(groceries, milk, eggs, dentist.copy(title = "Dentist \uD83D\uDD70 9am"))
        val viewModel = viewModel()
        viewModel.select(4, 10)
        viewModel.setTitle(4, "Dentist  9am")
        viewModel.setTitle(4, "Dentist \uD83E\uDD70 9am")

        viewModel.undo()

        assertEquals("Dentist \uD83D\uDD70 9am", viewModel.outline().last())
        assertEquals(Caret(4, 10), viewModel.state.value.caret)
    }

    @Test
    fun `returning to the app keeps what Undo can reverse when nothing changed elsewhere`() {
        val viewModel = viewModel()
        viewModel.select(4, 0)
        viewModel.indent()
        repository.todos = listOf(groceries, milk, eggs, dentist.copy(parentId = 1, position = 2))

        viewModel.onForeground()

        assertTrue(viewModel.state.value.canUndo)
        viewModel.undo()
        assertEquals(original, viewModel.outline())
    }

    @Test
    fun `a comment added elsewhere, such as by an assistant over MCP, keeps Undo on returning to the app, since Undo never touches comments`() {
        val viewModel = viewModel()
        viewModel.select(4, 0)
        viewModel.indent()
        repository.todos =
            listOf(
                groceries,
                milk.copy(commentCount = 1),
                eggs,
                dentist.copy(parentId = 1, position = 2),
            )

        viewModel.onForeground()

        assertTrue(viewModel.state.value.canUndo)
        viewModel.undo()
        assertEquals(original, viewModel.outline())
        assertEquals(1, viewModel.state.value.outline[2]!!.comments)
    }

    @Test
    fun `returning to the app after a change made elsewhere ends what Undo can reverse, so Undo never overwrites it`() {
        val viewModel = viewModel()
        viewModel.select(4, 0)
        viewModel.indent()
        repository.todos =
            listOf(
                groceries,
                milk.copy(title = "Oat milk"),
                eggs,
                dentist.copy(parentId = 1, position = 2),
            )

        viewModel.onForeground()
        viewModel.undo()

        assertFalse(viewModel.state.value.canUndo)
        assertEquals(listOf("PATCH 4 under 1 at 2", "GET", "GET icons"), repository.calls)
        assertEquals(listOf("Groceries", "  Oat milk", "  Eggs", "  Dentist"), viewModel.outline())
    }

    @Test
    fun `line breaks pasted into a title become one space each, as the server saves them, so returning to the app keeps Undo`() {
        val viewModel = viewModel()
        viewModel.select(4, 7)
        viewModel.setTitle(4, "Dentist\r\nat 9am\rsharp")
        viewModel.blur(4)
        repository.todos =
            listOf(groceries, milk, eggs, dentist.copy(title = "Dentist at 9am sharp"))

        viewModel.onForeground()

        assertEquals(
            listOf("PATCH 4 title \"Dentist at 9am sharp\"", "GET", "GET icons"),
            repository.calls,
        )
        assertEquals("Dentist at 9am sharp", viewModel.outline().last())
        assertTrue(viewModel.state.value.canUndo)
    }

    @Test
    fun `undoing a merge brings the row back, and later edits to it reach the server under its own id`() {
        val viewModel = viewModel()
        viewModel.deleteBackward(3)
        viewModel.undo()
        assertEquals(original, viewModel.outline())
        assertEquals(Caret(3, 0), viewModel.state.value.caret)

        viewModel.select(3, 4)
        viewModel.setTitle(3, "Eggs!")
        viewModel.blur(3)

        assertEquals(
            listOf(
                "PATCH 2 title \"MilkEggs\"",
                "DELETE 3",
                "RESTORE 3 under 1 at 1",
                "PATCH 2 title \"Milk\"",
                "PATCH 3 title \"Eggs!\"",
            ),
            repository.calls,
        )
    }

    @Test
    fun `undoing the delete of a row added here restores it by the id the server gave it, even after returning to the app reloaded the list`() {
        val viewModel = viewModel()
        viewModel.enter(2, 4)
        val key = viewModel.caretKey()
        viewModel.select(key, 0)
        viewModel.startDelete()
        viewModel.confirmDelete()
        viewModel.onForeground()

        viewModel.undo()

        assertEquals(
            listOf(
                "POST \"\" under 1 at 1",
                "DELETE 100",
                "GET",
                "GET icons",
                "RESTORE 100 under 1 at 1",
            ),
            repository.calls,
        )
        assertEquals(listOf("Groceries", "  Milk", "  ", "  Eggs", "Dentist"), viewModel.outline())
    }

    @Test
    fun `a comment written on a row whose create is still on its way is posted after it, under the id the server assigned`() {
        val viewModel = viewModel()
        repository.gate = CompletableDeferred()
        viewModel.enter(2, 4)
        val key = viewModel.caretKey()
        viewModel.openComments(key)

        assertTrue(viewModel.postComment("Ask for oat"))
        assertEquals(listOf("POST \"\" under 1 at 1"), repository.calls)
        repository.gate!!.complete(Unit)

        assertEquals(
            listOf(
                "POST \"\" under 1 at 1",
                "GET 100 timeline",
                "POST comment on 100 \"Ask for oat\"",
            ),
            repository.calls,
        )
    }

    @Test
    fun `a posted comment shows as sending until the server answers and then as posted, trimmed as the server keeps it`() {
        val viewModel = viewModel()
        viewModel.openComments(4)
        repository.gate = CompletableDeferred()

        viewModel.postComment("  Call at 9\n")
        assertEquals(listOf(created, Pending(-1, "Call at 9", now)), viewModel.comments().entries)
        repository.gate!!.complete(Unit)

        assertEquals(
            listOf(created, TimelineItem.Comment(500, "Call at 9", at = POSTED)),
            viewModel.comments().entries,
        )
        assertEquals(
            listOf("GET 4 timeline", "POST comment on 4 \"Call at 9\""),
            repository.calls,
        )
    }

    @Test
    fun `a blank comment is not posted, since the server refuses it and the log would show a comment that never saves`() {
        val viewModel = viewModel()
        viewModel.openComments(4)

        assertFalse(viewModel.postComment(" \n "))

        assertEquals(listOf("GET 4 timeline"), repository.calls)
        assertEquals(listOf(created), viewModel.comments().entries)
        assertEquals(0, viewModel.state.value.outline[4]!!.comments)
    }

    @Test
    fun `pictures upload as soon as they are chosen and go out with the comment in the order chosen, so the log shows them as picked`() {
        val viewModel = viewModel()
        viewModel.openComments(4)
        val first = commentPicture("000000000001")
        val second = commentPicture("000000000002")

        viewModel.attachImage(byteArrayOf(1))
        viewModel.attachImage(byteArrayOf(2))
        assertTrue(viewModel.postComment("Fixed, see the photos"))

        assertEquals(
            listOf(
                "GET 4 timeline",
                "POST comment image",
                "POST comment image",
                "POST comment on 4 \"Fixed, see the photos\" with images [${first.id}, ${second.id}]",
            ),
            repository.calls,
        )
        assertEquals(
            TimelineItem.Comment(
                500,
                "Fixed, see the photos",
                at = POSTED,
                images = listOf(first, second),
            ),
            viewModel.comments().entries.last(),
        )
        assertEquals(emptyList<Attachment>(), viewModel.comments().attachments)
    }

    @Test
    fun `a comment can be only pictures, so a photo needs no caption, while one with neither is still not posted`() {
        val viewModel = viewModel()
        viewModel.openComments(4)
        val photo = commentPicture("000000000001")

        assertFalse(viewModel.postComment(" "))
        viewModel.attachImage(byteArrayOf(1))
        assertTrue(viewModel.postComment(" "))

        assertEquals("POST comment on 4 \"\" with images [${photo.id}]", repository.calls.last())
        assertEquals(1, viewModel.state.value.outline[4]!!.comments)
    }

    @Test
    fun `a comment waits for its pictures to finish uploading, so it never goes out without one of them`() {
        val viewModel = viewModel()
        viewModel.openComments(4)
        repository.gate = CompletableDeferred()

        viewModel.attachImage(byteArrayOf(1))
        assertTrue(viewModel.comments().uploading)
        assertFalse(viewModel.postComment("Before"))
        repository.gate!!.complete(Unit)

        assertFalse(viewModel.comments().uploading)
        assertTrue(viewModel.postComment("Before"))
        assertEquals(
            "POST comment on 4 \"Before\" with images [${commentPicture("000000000001").id}]",
            repository.calls.last(),
        )
    }

    @Test
    fun `a picture the server refuses is dropped with the server's reason, so the member knows why it is not in the comment`() {
        val viewModel = viewModel()
        viewModel.openComments(4)
        repository.uploadFailure =
            ApiException.Invalid(mapOf("image" to "The image must be 2048 KB or smaller"))

        viewModel.attachImage(byteArrayOf(1))

        assertEquals(emptyList<Attachment>(), viewModel.comments().attachments)
        assertEquals("The image must be 2048 KB or smaller", viewModel.comments().problem)
        assertEquals(listOf("GET 4 timeline", "POST comment image"), repository.calls)
        assertNull(viewModel.state.value.notice)
    }

    @Test
    fun `a picture that cannot be read, or one past the four a comment holds, is refused with a reason instead of silently vanishing`() {
        val viewModel = viewModel()
        viewModel.openComments(4)

        viewModel.attachImage(null)
        assertEquals("The image could not be read.", viewModel.comments().problem)
        assertEquals(4, viewModel.roomForImages(6))
        assertEquals("A comment can have up to 4 images", viewModel.comments().problem)
        repeat(5) { viewModel.attachImage(byteArrayOf(it.toByte())) }

        assertEquals(4, viewModel.comments().attachments.size)
        assertEquals(4, repository.calls.count { it == "POST comment image" })
        assertEquals(0, viewModel.roomForImages(1))
    }

    @Test
    fun `a picture removed before posting is left out of the comment`() {
        val viewModel = viewModel()
        viewModel.openComments(4)
        viewModel.attachImage(byteArrayOf(1))
        viewModel.attachImage(byteArrayOf(2))

        viewModel.detachImage(viewModel.comments().attachments.first().key)
        viewModel.postComment("")

        assertEquals(
            "POST comment on 4 \"\" with images [${commentPicture("000000000002").id}]",
            repository.calls.last(),
        )
    }

    @Test
    fun `closing the log drops the pictures waiting to be posted, as it drops the text being typed`() {
        val viewModel = viewModel()
        viewModel.openComments(4)
        viewModel.attachImage(byteArrayOf(1))

        viewModel.closeComments()
        viewModel.openComments(4)

        assertEquals(emptyList<Attachment>(), viewModel.comments().attachments)
    }

    @Test
    fun `the pictures in a log are downloaded once each, and the member's own uploads are shown without downloading them back`() {
        val photo = commentPicture("000000000077")
        repository.commentImages[photo.url] = byteArrayOf(7)
        repository.timelines[4] =
            listOf(created, TimelineItem.Comment(9, "", at = POSTED, images = listOf(photo)))
        val viewModel = viewModel()
        val uploaded = commentPicture("000000000001")

        viewModel.openComments(4)
        viewModel.attachImage(byteArrayOf(1))
        viewModel.postComment("")
        viewModel.closeComments()
        viewModel.openComments(4)

        assertEquals(
            listOf(
                "GET 4 timeline",
                "GET ${photo.url}",
                "POST comment image",
                "POST comment on 4 \"\" with images [${uploaded.id}]",
                "GET 4 timeline",
            ),
            repository.calls,
        )
        assertArrayEquals(byteArrayOf(7), viewModel.state.value.pictures[photo.id])
        assertArrayEquals(byteArrayOf(1), viewModel.state.value.pictures[uploaded.id])
    }

    @Test
    fun `a comment with an https link shows the card the server made for it, with the picture fetched from the server rather than from the site`() {
        val body = "Try these https://example.com/pancakes"
        val picture = linkPreviewImageUrl("000000000001")
        val card = LinkPreview("https://example.com/pancakes", "Fluffy pancakes", picture)
        repository.timelines[4] = listOf(created, TimelineItem.Comment(9, body, at = POSTED))
        repository.previews[9] = card
        repository.previewImages[picture] = byteArrayOf(5)
        val viewModel = viewModel()

        viewModel.openComments(4)

        assertEquals(
            listOf("GET 4 timeline", "GET comment 9 link preview", "GET $picture"),
            repository.calls,
        )
        assertEquals(card, viewModel.state.value.previews[9L to body])
        assertArrayEquals(byteArrayOf(5), viewModel.state.value.pictures[picture])
    }

    @Test
    fun `comments without an https link never ask for a card, so a log without web pages costs no extra requests`() {
        repository.timelines[4] =
            listOf(
                created,
                TimelineItem.Comment(9, "Call at 9", at = POSTED),
                TimelineItem.Comment(10, "Old menu at http://example.com/menu", at = POSTED),
            )
        val viewModel = viewModel()

        viewModel.openComments(4)

        assertEquals(listOf("GET 4 timeline"), repository.calls)
        assertEquals(emptyMap<Pair<Long, String>, LinkPreview?>(), viewModel.state.value.previews)
    }

    @Test
    fun `a comment still being sent is asked for its card only once the server has saved it, since the server cannot make a card for a comment it does not have`() {
        val card = LinkPreview("https://example.com/pancakes", "Fluffy pancakes", null)
        repository.previews[500] = card
        val viewModel = viewModel()
        viewModel.openComments(4)
        repository.gate = CompletableDeferred()

        viewModel.postComment("See https://example.com/pancakes")
        assertEquals(
            listOf("GET 4 timeline", "POST comment on 4 \"See https://example.com/pancakes\""),
            repository.calls,
        )
        repository.gate!!.complete(Unit)

        assertEquals("GET comment 500 link preview", repository.calls.last())
        assertEquals(
            card,
            viewModel.state.value.previews[500L to "See https://example.com/pancakes"],
        )
    }

    @Test
    fun `a card is asked for once per comment text while the app runs, so reopening the log does not make the server fetch the page again`() {
        repository.timelines[4] =
            listOf(
                created,
                TimelineItem.Comment(9, "https://example.com/a", at = POSTED),
                TimelineItem.Comment(10, "https://example.com/no-title", at = POSTED),
            )
        repository.previews[9] = LinkPreview("https://example.com/a", "A", null)
        val viewModel = viewModel()

        viewModel.openComments(4)
        viewModel.closeComments()
        viewModel.openComments(4)

        assertEquals(
            listOf(
                "GET 4 timeline",
                "GET comment 10 link preview",
                "GET comment 9 link preview",
                "GET 4 timeline",
            ),
            repository.calls,
        )
        assertEquals(
            mapOf(
                (9L to "https://example.com/a") to LinkPreview("https://example.com/a", "A", null),
                (10L to "https://example.com/no-title") to null,
            ),
            viewModel.state.value.previews,
        )
    }

    @Test
    fun `an edited comment is asked for its card again once the server has saved the edit, so the card follows the link now written`() {
        repository.timelines[4] =
            listOf(created, TimelineItem.Comment(9, "https://example.com/a", at = POSTED))
        repository.previews[9] = LinkPreview("https://example.com/a", "A", null)
        val viewModel = viewModel()
        viewModel.openComments(4)
        val moved = LinkPreview("https://example.com/b", "B", null)
        repository.previews[9] = moved

        viewModel.editComment(9)
        viewModel.saveComment("https://example.com/b")

        assertEquals(
            listOf(
                "GET 4 timeline",
                "GET comment 9 link preview",
                "PATCH comment 9 \"https://example.com/b\"",
                "GET comment 9 link preview",
            ),
            repository.calls,
        )
        assertEquals(moved, viewModel.state.value.previews[9L to "https://example.com/b"])
    }

    @Test
    fun `an edit still on its way is not asked for its card, so the server never answers with the card of the text before the edit`() {
        repository.timelines[4] =
            listOf(
                created,
                TimelineItem.Comment(9, "https://example.com/a", at = POSTED),
                TimelineItem.Comment(10, "https://example.com/b", at = POSTED),
            )
        repository.previews[10] = LinkPreview("https://example.com/b", "B", null)
        val viewModel = viewModel()
        repository.previewGate = CompletableDeferred()
        viewModel.openComments(4)
        viewModel.editComment(9)
        repository.gate = CompletableDeferred()

        viewModel.saveComment("https://example.com/c")
        repository.previewGate!!.complete(Unit)
        assertEquals(
            listOf(
                "GET 4 timeline",
                "GET comment 10 link preview",
                "PATCH comment 9 \"https://example.com/c\"",
            ),
            repository.calls,
        )
        repository.previews[9] = LinkPreview("https://example.com/c", "C", null)
        repository.gate!!.complete(Unit)

        assertEquals("GET comment 9 link preview", repository.calls.last())
        assertEquals(
            LinkPreview("https://example.com/c", "C", null),
            viewModel.state.value.previews[9L to "https://example.com/c"],
        )
    }

    @Test
    fun `a comment open in the editor is not asked for its card until the editor closes, as no card shows under the editor`() {
        repository.timelines[4] =
            listOf(
                created,
                TimelineItem.Comment(9, "https://example.com/a", at = POSTED),
                TimelineItem.Comment(10, "https://example.com/b", at = POSTED),
            )
        val viewModel = viewModel()
        repository.previewGate = CompletableDeferred()
        viewModel.openComments(4)

        viewModel.editComment(9)
        repository.previewGate!!.complete(Unit)
        assertEquals(listOf("GET 4 timeline", "GET comment 10 link preview"), repository.calls)
        viewModel.cancelEditComment()

        assertEquals("GET comment 9 link preview", repository.calls.last())
    }

    @Test
    fun `a server without link cards shows no card and no message, and is asked again the next time the log opens`() {
        val body = "https://example.com/a"
        repository.timelines[4] = listOf(created, TimelineItem.Comment(9, body, at = POSTED))
        repository.previewFailure = ApiException.NotFound(9)
        val viewModel = viewModel()

        viewModel.openComments(4)
        viewModel.onForeground()

        assertNull(viewModel.state.value.notice)
        assertFalse(viewModel.comments().failed)
        assertEquals(emptyMap<Pair<Long, String>, LinkPreview?>(), viewModel.state.value.previews)
        assertEquals(
            listOf(
                "GET 4 timeline",
                "GET comment 9 link preview",
                "GET",
                "GET icons",
                "GET 4 timeline",
            ),
            repository.calls,
        )

        repository.previewFailure = null
        repository.previews[9] = LinkPreview(body, "A", null)
        viewModel.closeComments()
        viewModel.openComments(4)

        assertEquals("GET comment 9 link preview", repository.calls.last())
        assertEquals(LinkPreview(body, "A", null), viewModel.state.value.previews[9L to body])
    }

    @Test
    fun `the text of a comment with pictures can be cleared, while a comment without pictures still needs text`() {
        val photo = commentPicture("000000000077")
        repository.timelines[4] =
            listOf(
                created,
                TimelineItem.Comment(9, "Rusty chain", at = POSTED, images = listOf(photo)),
                TimelineItem.Comment(10, "Ordered a new one", at = POSTED),
            )
        val viewModel = viewModel()
        viewModel.openComments(4)

        viewModel.editComment(10)
        assertFalse(viewModel.saveComment(" "))
        viewModel.editComment(9)
        assertTrue(viewModel.saveComment(" "))

        assertEquals("PATCH comment 9 \"\"", repository.calls.last())
        assertEquals(
            TimelineItem.Comment(9, "", at = POSTED, editedAt = POSTED, images = listOf(photo)),
            viewModel.comments().entries[1],
        )
    }

    @Test
    fun `a comment counts on its row at once and keeps Backspace from joining the row away, before the server answers`() {
        val viewModel = viewModel()
        viewModel.openComments(3)
        repository.gate = CompletableDeferred()

        viewModel.postComment("free-range")

        assertEquals(1, viewModel.state.value.rows[2].comments)
        assertFalse(viewModel.deleteBackward(3))
        assertEquals(original, viewModel.outline())
    }

    @Test
    fun `comments stay out of Undo, so Undo takes back the last outline edit and never what was written in the log`() {
        val viewModel = viewModel()
        viewModel.select(4, 0)
        viewModel.indent()
        viewModel.openComments(4)
        viewModel.postComment("Call at 9")

        viewModel.undo()

        assertEquals(
            listOf(
                "PATCH 4 under 1 at 2",
                "GET 4 timeline",
                "POST comment on 4 \"Call at 9\"",
                "PATCH 4 under null at 1",
            ),
            repository.calls,
        )
        assertEquals(1, viewModel.state.value.outline[4]!!.comments)
        assertFalse(viewModel.state.value.canUndo)
    }

    @Test
    fun `a comment that fails to post is reported and the outline and log are reloaded like any failed change, so it never looks saved`() {
        val viewModel = viewModel()
        viewModel.openComments(4)
        repository.failure = IOException("offline")

        viewModel.postComment("Call at 9")

        assertEquals(
            listOf(
                "GET 4 timeline",
                "POST comment on 4 \"Call at 9\"",
                "GET",
                "GET icons",
                "GET 4 timeline",
            ),
            repository.calls,
        )
        assertEquals("Can't connect. Check your connection.", viewModel.state.value.notice?.text)
        assertEquals(listOf(created), viewModel.comments().entries)
        assertEquals(0, viewModel.state.value.outline[4]!!.comments)
    }

    @Test
    fun `a comment posted while the log is still loading shows as sending at once, so the text just posted never seems to vanish`() {
        val viewModel = viewModel()
        repository.gate = CompletableDeferred()
        viewModel.openComments(4)

        viewModel.postComment("Call at 9")

        assertEquals(listOf(Pending(-1, "Call at 9", now)), viewModel.comments().entries)
    }

    @Test
    fun `a comment posted after the log failed to load reloads the log, so it shows the todo's whole history and not only the new comment`() {
        val viewModel = viewModel()
        repository.failure = IOException("offline")
        viewModel.openComments(4)

        viewModel.postComment("Call at 9")

        assertEquals(
            listOf("GET 4 timeline", "POST comment on 4 \"Call at 9\"", "GET 4 timeline"),
            repository.calls,
        )
        assertEquals(
            listOf(created, TimelineItem.Comment(500, "Call at 9", at = POSTED)),
            viewModel.comments().entries,
        )
        assertFalse(viewModel.comments().failed)
    }

    @Test
    fun `a comment queued behind one that fails is not sent, like any change after a failure, so the log never holds comments out of the order they were written`() {
        val viewModel = viewModel()
        viewModel.openComments(4)
        repository.gate = CompletableDeferred()
        viewModel.postComment("Call at 9")
        viewModel.postComment("Booked for Tuesday")
        repository.failure = IOException("offline")

        repository.gate!!.complete(Unit)

        assertEquals(
            listOf(
                "GET 4 timeline",
                "POST comment on 4 \"Call at 9\"",
                "GET",
                "GET icons",
                "GET 4 timeline",
            ),
            repository.calls,
        )
        assertEquals("Can't connect. Check your connection.", viewModel.state.value.notice?.text)
        assertEquals(listOf(created), viewModel.comments().entries)
    }

    @Test
    fun `an edited comment shows the new text at once and then the server's copy marked as edited`() {
        repository.timelines[4] = listOf(created, TimelineItem.Comment(9, "Call at 9", at = POSTED))
        val viewModel = viewModel()
        viewModel.openComments(4)
        viewModel.editComment(9)
        repository.gate = CompletableDeferred()

        assertTrue(viewModel.saveComment(" Call at 10 "))
        assertNull(viewModel.comments().editing)
        assertEquals(
            TimelineItem.Comment(9, "Call at 10", at = POSTED),
            viewModel.comments().entries[1],
        )
        repository.gate!!.complete(Unit)

        assertEquals(
            TimelineItem.Comment(9, "Call at 10", at = POSTED, editedAt = POSTED),
            viewModel.comments().entries[1],
        )
        assertEquals(
            listOf("GET 4 timeline", "PATCH comment 9 \"Call at 10\""),
            repository.calls,
        )
    }

    @Test
    fun `a comment edited after it was deleted elsewhere says the comment is gone and reloads, so the edit is never taken as saved`() {
        repository.timelines[4] = listOf(created, TimelineItem.Comment(9, "Call at 9", at = POSTED))
        val viewModel = viewModel()
        viewModel.openComments(4)
        viewModel.editComment(9)
        repository.timelines[4] = listOf(created)
        repository.failure = ApiException.NotFound(9)

        viewModel.saveComment("Call at 10")

        assertEquals("This comment has been deleted.", viewModel.state.value.notice?.text)
        assertEquals(listOf(created), viewModel.comments().entries)
    }

    @Test
    fun `deleting a comment asks first, then takes it off the log and the row's count at once`() {
        val logged = TimelineItem.Comment(9, "free-range", at = POSTED)
        repository.todos = listOf(groceries, milk, eggs.copy(commentCount = 1), dentist)
        repository.timelines[3] = listOf(created, logged)
        val viewModel = viewModel()
        viewModel.openComments(3)

        viewModel.startDeleteComment(logged)
        assertEquals(logged, viewModel.comments().deleting)
        assertEquals(listOf("GET 3 timeline"), repository.calls)
        viewModel.confirmDeleteComment()

        assertEquals(listOf("GET 3 timeline", "DELETE comment 9"), repository.calls)
        assertEquals(listOf(created), viewModel.comments().entries)
        assertNull(viewModel.comments().deleting)
        assertEquals(0, viewModel.state.value.outline[3]!!.comments)
    }

    @Test
    fun `deleting a comment already deleted elsewhere counts as done, so nothing is reported or reloaded`() {
        val logged = TimelineItem.Comment(9, "free-range", at = POSTED)
        repository.timelines[3] = listOf(created, logged)
        val viewModel = viewModel()
        viewModel.openComments(3)
        repository.failure = ApiException.NotFound(9)

        viewModel.startDeleteComment(logged)
        viewModel.confirmDeleteComment()

        assertEquals(listOf("GET 3 timeline", "DELETE comment 9"), repository.calls)
        assertNull(viewModel.state.value.notice)
    }

    @Test
    fun `completing or reopening the todo while its log is open adds the event at once, before the server answers`() {
        val viewModel = viewModel()
        viewModel.openComments(4)
        repository.gate = CompletableDeferred()
        viewModel.select(4, 0)

        viewModel.toggleCompleted()
        viewModel.toggleCompleted()

        assertEquals(
            listOf(
                created,
                TimelineItem.Event(TimelineItem.Event.Kind.Completed, now),
                TimelineItem.Event(TimelineItem.Event.Kind.Reopened, now),
            ),
            viewModel.comments().entries,
        )
    }

    @Test
    fun `Mark done in the log completes the todo there and Reopen brings it back, without moving the cursor to a row behind the log`() {
        val viewModel = viewModel()
        viewModel.openComments(4)

        viewModel.finishTodo()

        assertTrue(viewModel.state.value.outline[4]!!.completed)
        assertNull(viewModel.state.value.caret)
        assertNull(viewModel.state.value.editing)
        assertEquals(
            listOf(created, TimelineItem.Event(TimelineItem.Event.Kind.Completed, POSTED)),
            viewModel.comments().entries,
        )

        viewModel.finishTodo()

        assertFalse(viewModel.state.value.outline[4]!!.completed)
        assertEquals(
            listOf(
                "GET 4 timeline",
                "PATCH 4 completed true",
                "GET 4 timeline",
                "PATCH 4 completed false",
                "GET 4 timeline",
            ),
            repository.calls,
        )
    }

    @Test
    fun `Mark done in the log on a todo with open todos under it asks first, as the outline does, and cancelling changes nothing`() {
        val viewModel = viewModel()
        viewModel.openComments(1)

        viewModel.finishTodo()
        assertTrue(viewModel.comments().finishing)
        viewModel.cancelFinish()

        assertFalse(viewModel.comments().finishing)
        assertEquals(listOf("GET 1 timeline"), repository.calls)
        assertTrue(viewModel.state.value.rows.none { it.completed })

        viewModel.finishTodo()
        viewModel.confirmFinish()

        assertFalse(viewModel.comments().finishing)
        assertEquals(
            listOf("GET 1 timeline", "PATCH 1 completed true", "GET 1 timeline"),
            repository.calls,
        )
        assertEquals(
            listOf(true, true, true, false),
            viewModel.state.value.rows.map { it.completed },
        )
    }

    @Test
    fun `with completed todos hidden, Mark done in the log keeps the log open on the todo, so it can be reopened there`() {
        val viewModel = viewModel()
        viewModel.toggleShowCompleted()
        viewModel.openComments(4)

        viewModel.finishTodo()

        assertEquals(listOf("Groceries", "  Milk", "  Eggs"), viewModel.outline())
        assertEquals(4L, viewModel.comments().key)

        viewModel.finishTodo()

        assertEquals(original, viewModel.outline())
    }

    @Test
    fun `Mark done in the log posts nothing, so pictures still uploading stay in the draft to be posted with the note being written`() {
        val viewModel = viewModel()
        viewModel.openComments(4)
        repository.gate = CompletableDeferred()
        viewModel.attachImage(byteArrayOf(1))

        viewModel.finishTodo()

        assertTrue(viewModel.state.value.outline[4]!!.completed)
        assertEquals(1, viewModel.comments().attachments.size)
        repository.gate!!.complete(Unit)

        assertTrue(repository.calls.none { it.startsWith("POST comment on") })
        assertEquals(1, viewModel.comments().attachments.size)
        assertEquals(0, viewModel.state.value.outline[4]!!.comments)
    }

    @Test
    fun `a link the server cannot make a card for is marked so while the log is open, so its card stops waiting and shows the link itself`() {
        val body = "https://example.com/a"
        repository.timelines[4] = listOf(created, TimelineItem.Comment(9, body, at = POSTED))
        repository.previewFailure = ApiException.NotFound(9)
        val viewModel = viewModel()

        viewModel.openComments(4)

        assertEquals(setOf(9L to body), viewModel.comments().cardless)

        repository.previewFailure = null
        repository.previews[9] = LinkPreview(body, "A", null)
        viewModel.closeComments()
        viewModel.openComments(4)

        assertEquals(emptySet<Pair<Long, String>>(), viewModel.comments().cardless)
        assertEquals(LinkPreview(body, "A", null), viewModel.state.value.previews[9L to body])
    }

    @Test
    fun `completing the todo while its log is still loading keeps Completed in the log, since a log read before the change cannot hold it`() {
        val viewModel = viewModel()
        repository.gate = CompletableDeferred()
        viewModel.openComments(4)
        viewModel.select(4, 0)
        viewModel.toggleCompleted()

        repository.gate!!.complete(Unit)

        assertEquals(
            listOf("GET 4 timeline", "PATCH 4 completed true", "GET 4 timeline"),
            repository.calls,
        )
        assertEquals(
            listOf(created, TimelineItem.Event(TimelineItem.Event.Kind.Completed, POSTED)),
            viewModel.comments().entries,
        )
    }

    @Test
    fun `returning to the app reloads the open log, but not while a comment is still on its way`() {
        val viewModel = viewModel()
        viewModel.openComments(4)
        viewModel.onForeground()
        assertEquals(
            listOf("GET 4 timeline", "GET", "GET icons", "GET 4 timeline"),
            repository.calls,
        )
        repository.calls.clear()
        repository.gate = CompletableDeferred()

        viewModel.postComment("Call at 9")
        viewModel.onForeground()
        repository.gate!!.complete(Unit)

        assertEquals(listOf("POST comment on 4 \"Call at 9\""), repository.calls)
    }

    @Test
    fun `a log that fails to load says so and loads when tried again, without reloading the outline or ending Undo`() {
        val viewModel = viewModel()
        viewModel.select(4, 0)
        viewModel.indent()
        repository.failure = IOException("offline")

        viewModel.openComments(4)
        assertTrue(viewModel.comments().failed)
        assertNull(viewModel.state.value.notice)
        assertTrue(viewModel.state.value.canUndo)
        viewModel.retryComments()

        assertFalse(viewModel.comments().failed)
        assertEquals(listOf(created), viewModel.comments().entries)
        assertEquals(
            listOf("PATCH 4 under 1 at 2", "GET 4 timeline", "GET 4 timeline"),
            repository.calls,
        )
    }

    @Test
    fun `the open log closes when its todo is gone after a reload, so it never shows a todo that no longer exists`() {
        val viewModel = viewModel()
        viewModel.openComments(4)
        repository.todos = listOf(groceries, milk, eggs)

        viewModel.onForeground()

        assertNull(viewModel.state.value.comments)
    }

    @Test
    fun `a change the server rejects or never receives is reported and the outline is reloaded so it never shows unsaved work`() {
        for (failure in listOf(ApiException.Invalid(), IOException("offline"))) {
            val viewModel = viewModel()
            repository.failure = failure
            viewModel.select(2, 0)
            viewModel.outdent()
            assertEquals(listOf("PATCH 2 under null at 1", "GET", "GET icons"), repository.calls)
            assertEquals(original, viewModel.outline())
            assertNotNull(viewModel.state.value.notice)
            assertFalse(viewModel.state.value.canUndo)
        }
    }

    @Test
    fun `a change cut off because the phone locked keeps the member signed in and asks them to unlock instead of blaming the connection`() {
        val viewModel = viewModel()
        repository.failure = DeviceLockedException()
        viewModel.select(2, 0)
        viewModel.outdent()

        assertEquals(AuthState.SignedIn, viewModel.state.value.auth)
        assertEquals("Unlock your phone, then try again.", viewModel.state.value.notice?.text)
    }

    @Test
    fun `deleting a todo already deleted elsewhere counts as done and keeps the edits made meanwhile and Undo`() {
        val viewModel = viewModel()
        repository.todos = listOf(groceries, milk, eggs)
        repository.gate = CompletableDeferred()
        viewModel.select(4, 3)
        viewModel.startDelete()
        viewModel.confirmDelete()
        viewModel.select(2, 4)
        viewModel.setTitle(2, "Milk, oat")
        viewModel.blur(2)
        viewModel.select(3, 0)
        viewModel.toggleCompleted()
        repository.failure = ApiException.NotFound(4)

        repository.gate!!.complete(Unit)

        assertEquals(
            listOf("DELETE 4", "PATCH 2 title \"Milk, oat\"", "PATCH 3 completed true"),
            repository.calls,
        )
        assertEquals(listOf("Groceries", "  Milk, oat", "  Eggs"), viewModel.outline())
        assertTrue(viewModel.state.value.rows[2].completed)
        assertNotNull(viewModel.state.value.notice?.undo)
        assertTrue(viewModel.state.value.canUndo)
    }

    @Test
    fun `deleting a todo that gained a todo under it elsewhere is reported and reloaded, so it never vanishes only here`() {
        val viewModel = viewModel()
        repository.todos = listOf(groceries, milk, eggs, dentist, Todo(5, 4, 0, "Insurance card"))
        repository.failure = ApiException.Server(409)
        viewModel.select(4, 3)
        viewModel.startDelete()
        viewModel.confirmDelete()

        assertEquals(listOf("DELETE 4", "GET", "GET icons"), repository.calls)
        assertEquals(original + "  Insurance card", viewModel.outline())
        assertEquals("The server returned an error (409).", viewModel.state.value.notice?.text)
        assertFalse(viewModel.state.value.canUndo)
    }

    @Test
    fun `editing a todo deleted elsewhere says it was deleted and reloads, so the edit is never taken as saved`() {
        val viewModel = viewModel()
        repository.todos = listOf(groceries, milk, eggs)
        repository.failure = ApiException.NotFound(4)
        viewModel.select(4, 7)
        viewModel.setTitle(4, "Dentist at 9")
        viewModel.blur(4)

        assertEquals(listOf("PATCH 4 title \"Dentist at 9\"", "GET", "GET icons"), repository.calls)
        assertEquals(listOf("Groceries", "  Milk", "  Eggs"), viewModel.outline())
        assertEquals("This todo has been deleted.", viewModel.state.value.notice?.text)
        assertFalse(viewModel.state.value.canUndo)
    }

    @Test
    fun `a link no app can open is reported where every other message is, so the tap is never silently ignored`() {
        val viewModel = viewModel()

        viewModel.openLink("https://example.com/") { throw ActivityNotFoundException() }

        assertEquals("No app can open this link.", viewModel.state.value.notice?.text)
    }

    @Test
    fun `a link an app opens is handed over as tapped and reports nothing, so no failure is claimed`() {
        val viewModel = viewModel()
        val opened = mutableListOf<String>()

        viewModel.openLink("https://example.com/") { opened += it }

        assertEquals(listOf("https://example.com/"), opened)
        assertNull(viewModel.state.value.notice)
    }

    @Test
    fun `returning to the app with a row still focused shows what was changed on the web meanwhile`() {
        val viewModel = viewModel()
        viewModel.select(2, 4)
        repository.todos = listOf(groceries, milk.copy(title = "Oat milk"), eggs, dentist)

        viewModel.onForeground()

        assertEquals(listOf("GET", "GET icons"), repository.calls)
        assertEquals(listOf("Groceries", "  Oat milk", "  Eggs", "Dentist"), viewModel.outline())
        assertEquals(2L, viewModel.state.value.editing)
    }

    @Test
    fun `a toolbar action after a reload renamed the focused row keeps the cursor at the end of the new title, where the screen put it, instead of where it was before`() {
        val viewModel = viewModel()
        viewModel.select(4, 3)
        repository.todos = listOf(groceries, milk, eggs, dentist.copy(title = "ab😀 Dentist"))
        viewModel.onForeground()

        viewModel.indent()

        assertEquals(Caret(4, "ab😀 Dentist".length), viewModel.state.value.caret)
    }

    @Test
    fun `a toolbar action after a reload that left the focused title as it was keeps the cursor where the user put it, as the screen does, so the caret never jumps to the end`() {
        val viewModel = viewModel()
        viewModel.select(4, 3)
        repository.todos = listOf(groceries, milk.copy(title = "Oat milk"), eggs, dentist)
        viewModel.onForeground()

        viewModel.indent()

        assertEquals(Caret(4, 3), viewModel.state.value.caret)
    }

    @Test
    fun `returning to the app after the first load failed loads the outline instead of spinning forever`() {
        repository.failure = IOException("offline")
        val viewModel = viewModel()
        assertFalse(viewModel.state.value.loaded)

        viewModel.onForeground()

        assertEquals(listOf("GET", "GET icons"), repository.calls)
        assertTrue(viewModel.state.value.loaded)
        assertEquals(original, viewModel.outline())
    }

    @Test
    fun `a load that succeeds after a failed one takes back its Retry, so a stale Retry never reloads over unsent typing`() {
        repository.failure = IOException("offline")
        val viewModel = viewModel()
        assertNotNull(viewModel.state.value.notice?.retry)

        viewModel.onForeground()

        assertTrue(viewModel.state.value.loaded)
        assertEquals(original, viewModel.outline())
        assertNull(viewModel.state.value.notice)
    }

    @Test
    fun `stats opened while the retried first load is in flight do not leave the outline spinning forever`() {
        repository.failure = IOException("offline")
        val viewModel = viewModel()
        repository.gate = CompletableDeferred()
        viewModel.onForeground()
        viewModel.openStats()

        repository.gate!!.complete(Unit)

        assertEquals(listOf("GET", "GET icons", "GET stats in Asia/Tokyo"), repository.calls)
        assertTrue(viewModel.state.value.loaded)
        assertEquals(original, viewModel.outline())
    }

    @Test
    fun `returning to the app waits until every change is saved so a reload never drops one`() {
        val viewModel = viewModel()
        viewModel.select(2, 4)
        viewModel.setTitle(2, "Oat milk")
        viewModel.onForeground()
        assertEquals(emptyList<String>(), repository.calls)

        repository.gate = CompletableDeferred()
        viewModel.toggleCompleted()
        viewModel.onForeground()
        repository.gate!!.complete(Unit)
        assertEquals(
            listOf("PATCH 2 title \"Oat milk\"", "PATCH 2 completed true"),
            repository.calls,
        )

        viewModel.onForeground()

        assertEquals(
            listOf("PATCH 2 title \"Oat milk\"", "PATCH 2 completed true", "GET", "GET icons"),
            repository.calls,
        )
    }

    @Test
    fun `text typed while the reload on return is in flight is kept instead of the older server copy`() {
        val viewModel = viewModel()
        viewModel.select(2, 4)
        repository.gate = CompletableDeferred()
        viewModel.onForeground()

        viewModel.setTitle(2, "Milk, oat")
        repository.gate!!.complete(Unit)
        dispatcher.scheduler.advanceTimeBy(501)

        assertEquals(listOf("Groceries", "  Milk, oat", "  Eggs", "Dentist"), viewModel.outline())
        assertEquals(listOf("GET", "GET icons", "PATCH 2 title \"Milk, oat\""), repository.calls)
    }

    @Test
    fun `an expired login returns to the login screen with the reason`() {
        val viewModel = viewModel()
        repository.failure = ApiException.NotSignedIn()
        viewModel.select(2, 0)
        viewModel.toggleCompleted()
        val state = viewModel.state.value
        assertEquals(AuthState.SignedOut, state.auth)
        assertTrue(state.rows.isEmpty())
        assertNotNull(state.loginError)
    }

    @Test
    fun `a first launch asks for the server instead of connecting anywhere`() {
        settings.baseUrl = null
        val viewModel = viewModel()
        assertEquals(AuthState.NoServer, viewModel.state.value.auth)
        assertTrue(opened.isEmpty())
    }

    @Test
    fun `an address copied from the browser is saved as the server's https root, so the API and the sign-in go to the server and not to that page`() {
        settings.baseUrl = null
        val viewModel = viewModel()

        viewModel.setServer(" Nestodo.example.com/today?from=https://example.com/ ")

        val state = viewModel.state.value
        assertEquals("https://nestodo.example.com/".toHttpUrl(), settings.baseUrl)
        assertEquals(listOf("https://nestodo.example.com/".toHttpUrl()), opened)
        assertEquals(AuthState.SignedIn, state.auth)
        assertEquals("nestodo.example.com", state.server)
        assertTrue(state.loaded)
    }

    @Test
    fun `a server set up here shows the todos it was checked with instead of fetching them again`() {
        settings.baseUrl = null
        val viewModel = viewModel()

        viewModel.setServer("nestodo.example.com")

        assertEquals(listOf("GET", "GET icons", "GET profile"), repository.calls)
        assertEquals(original, viewModel.outline())
    }

    @Test
    fun `the address form stays up while the server is checked, so a typo can be fixed without tapping the field again`() {
        settings.baseUrl = null
        val viewModel = viewModel()
        repository.gate = CompletableDeferred()

        viewModel.setServer("nestodo.example.com")

        assertEquals(AuthState.CheckingServer, viewModel.state.value.auth)
        repository.gate!!.complete(Unit)
        assertEquals(AuthState.SignedIn, viewModel.state.value.auth)
    }

    @Test
    fun `a server the phone fails to save is reported instead of opened, so the next launch does not ask for it again without warning`() {
        settings.baseUrl = null
        settings.baseUrlFailure = IOException("disk full")
        val viewModel = viewModel()

        viewModel.setServer("nestodo.example.com")

        val state = viewModel.state.value
        assertEquals(AuthState.NoServer, state.auth)
        assertEquals("Couldn't save the server. Try again.", state.loginError)
    }

    @Test
    fun `another server the phone fails to save keeps the current one and its sign-in, so a restart does not return to a server already signed out of`() {
        val viewModel = viewModel()
        viewModel.changeServer()
        settings.baseUrlFailure = IOException("disk full")

        viewModel.setServer("other.example.com")

        val state = viewModel.state.value
        assertEquals(AuthState.NoServer, state.auth)
        assertEquals("Couldn't save the server. Try again.", state.loginError)
        assertFalse(backend.loggedOut)
        assertEquals("https://nestodo.example.com/".toHttpUrl(), settings.baseUrl)
    }

    @Test
    fun `a server behind Access is saved before signing in, so the sign-in that follows goes to it`() {
        settings.baseUrl = null
        backend.signedIn = false
        val viewModel = viewModel()

        viewModel.setServer("nestodo.example.com")

        assertEquals(AuthState.SignedOut, viewModel.state.value.auth)
        assertEquals("https://nestodo.example.com/".toHttpUrl(), settings.baseUrl)
    }

    @Test
    fun `an address that can't be reached is not saved, so the next launch asks again instead of failing on a typo`() {
        settings.baseUrl = null
        backend.failure = IOException("no such host")
        val viewModel = viewModel()

        viewModel.setServer("nestodo.exmaple.com")

        val state = viewModel.state.value
        assertEquals(AuthState.NoServer, state.auth)
        assertEquals(
            "Can't reach this server. Check the address and your connection.",
            state.loginError,
        )
        assertNull(settings.baseUrl)
    }

    @Test
    fun `a site that answers without a todo list is not saved, since the outline could never load from it`() {
        settings.baseUrl = null
        repository.failure = ApiException.Server(404)
        val viewModel = viewModel()

        viewModel.setServer("example.com")

        val state = viewModel.state.value
        assertEquals(AuthState.NoServer, state.auth)
        assertEquals("Couldn't find Nestodo at this address.", state.loginError)
        assertNull(settings.baseUrl)
    }

    @Test
    fun `text that is not an address asks for one instead of trying to connect`() {
        settings.baseUrl = null
        val viewModel = viewModel()

        viewModel.setServer("my server")

        assertEquals(AuthState.NoServer, viewModel.state.value.auth)
        assertEquals(
            "Enter an address such as nestodo.example.com.",
            viewModel.state.value.loginError,
        )
        assertTrue(opened.isEmpty())
    }

    @Test
    fun `a plain http address is refused before any request, so the sign-in and the todos never travel unencrypted`() {
        settings.baseUrl = null
        val viewModel = viewModel()

        viewModel.setServer("http://nestodo.example.com")

        assertEquals(
            "Enter an address that starts with https://.",
            viewModel.state.value.loginError,
        )
        assertTrue(opened.isEmpty())
        assertNull(settings.baseUrl)
    }

    @Test
    fun `a debug build reaches the dev server over http on a host its network config allows`() {
        settings.baseUrl = null
        val viewModel =
            TodoViewModel(::backendAt, settings, cache, cleartextAllowed = { it == "10.0.2.2" })

        viewModel.setServer("http://10.0.2.2:5173")

        assertEquals("http://10.0.2.2:5173/".toHttpUrl(), settings.baseUrl)
        assertEquals("http://10.0.2.2:5173", viewModel.state.value.server)
    }

    @Test
    fun `tapping Change server in Settings by mistake keeps the server and its sign-in, so Cancel goes back to Settings without signing in again`() {
        val viewModel = viewModel()
        viewModel.openSettings()

        viewModel.changeServer()
        val form = viewModel.state.value
        assertEquals(AuthState.NoServer, form.auth)
        assertTrue(form.changingServer)
        assertEquals("nestodo.example.com", form.server)
        assertEquals("https://nestodo.example.com/".toHttpUrl(), settings.baseUrl)

        viewModel.cancelChangeServer()

        val state = viewModel.state.value
        assertEquals(Screen.Settings, state.screen)
        assertTrue(state.settings is SettingsState.Loaded)
        assertEquals(original, viewModel.outline())
        assertFalse(backend.loggedOut)
    }

    @Test
    fun `another server entered from Settings opens on its todos, since the settings shown were the old server's`() {
        val viewModel = viewModel()
        viewModel.openSettings()
        viewModel.changeServer()

        viewModel.setServer("other.example.com")

        val state = viewModel.state.value
        assertEquals(Screen.Todos, state.screen)
        assertNull(state.settings)
    }

    @Test
    fun `entering another server signs out of the old one, so its sign-in is not left on the phone`() {
        val viewModel = viewModel()
        viewModel.changeServer()

        viewModel.setServer("other.example.com")

        val state = viewModel.state.value
        assertEquals(AuthState.SignedIn, state.auth)
        assertFalse(state.changingServer)
        assertEquals("other.example.com", state.server)
        assertEquals("https://other.example.com/".toHttpUrl(), settings.baseUrl)
        assertTrue(backend.loggedOut)
    }

    @Test
    fun `the new server opens only after the old sign-in is deleted, so switching straight back cannot lose a new sign-in`() {
        val viewModel = viewModel()
        viewModel.changeServer()
        backend.logoutGate = CompletableDeferred()

        viewModel.setServer("other.example.com")
        assertEquals(AuthState.CheckingServer, viewModel.state.value.auth)

        backend.logoutGate!!.complete(Unit)
        assertEquals(AuthState.SignedIn, viewModel.state.value.auth)
        assertTrue(backend.loggedOut)
    }

    @Test
    fun `entering the same server again keeps its sign-in instead of signing out of it`() {
        val viewModel = viewModel()
        viewModel.changeServer()

        viewModel.setServer("nestodo.example.com")

        assertEquals(AuthState.SignedIn, viewModel.state.value.auth)
        assertFalse(backend.loggedOut)
    }

    @Test
    fun `a first launch has no server to go back to, so the address form offers no Cancel`() {
        settings.baseUrl = null
        val viewModel = viewModel()

        viewModel.cancelChangeServer()

        val state = viewModel.state.value
        assertEquals(AuthState.NoServer, state.auth)
        assertFalse(state.changingServer)
        assertTrue(opened.isEmpty())
    }

    @Test
    fun `stats are fetched after the changes made before opening them, so a todo just completed is counted`() {
        val viewModel = viewModel()
        repository.gate = CompletableDeferred()
        viewModel.select(2, 0)
        viewModel.toggleCompleted()
        viewModel.openStats()
        assertEquals(StatsState.Loading, viewModel.state.value.stats)

        repository.gate!!.complete(Unit)

        assertEquals(listOf("PATCH 2 completed true", "GET stats in Asia/Tokyo"), repository.calls)
        assertEquals(StatsState.Loaded(repository.days), viewModel.state.value.stats)
    }

    @Test
    fun `stats opened while the outline reloads still arrive instead of loading forever`() {
        val viewModel = viewModel()
        repository.gate = CompletableDeferred()
        viewModel.refresh()
        viewModel.openStats()

        repository.gate!!.complete(Unit)

        assertEquals(listOf("GET", "GET icons", "GET stats in Asia/Tokyo"), repository.calls)
        assertEquals(StatsState.Loaded(repository.days), viewModel.state.value.stats)
    }

    @Test
    fun `stats that fail to load say why and load when opened again`() {
        val viewModel = viewModel()
        repository.failure = IOException("offline")
        viewModel.openStats()
        assertEquals(
            StatsState.Failed("Can't connect. Check your connection."),
            viewModel.state.value.stats,
        )

        viewModel.openStats()

        assertEquals(StatsState.Loaded(repository.days), viewModel.state.value.stats)
    }

    @Test
    fun `stats that arrive after going back to the outline do not open the stats screen again`() {
        val viewModel = viewModel()
        repository.gate = CompletableDeferred()
        viewModel.openStats()
        viewModel.closeStats()

        repository.gate!!.complete(Unit)

        assertNull(viewModel.state.value.stats)
    }

    @Test
    fun `stats asked for before leaving and reopening the screen are not shown on the reopened one`() {
        val viewModel = viewModel()
        val first = CompletableDeferred<Unit>()
        repository.gate = first
        viewModel.openStats()
        viewModel.closeStats()
        viewModel.openStats()
        repository.gate = CompletableDeferred()

        first.complete(Unit)

        assertEquals(StatsState.Loading, viewModel.state.value.stats)
        repository.gate!!.complete(Unit)
        assertEquals(
            listOf("GET stats in Asia/Tokyo", "GET stats in Asia/Tokyo"),
            repository.calls,
        )
        assertEquals(StatsState.Loaded(repository.days), viewModel.state.value.stats)
    }

    @Test
    fun `an expired login while opening stats returns to the login screen with the reason`() {
        val viewModel = viewModel()
        repository.failure = ApiException.NotSignedIn()
        viewModel.openStats()
        val state = viewModel.state.value
        assertEquals(AuthState.SignedOut, state.auth)
        assertNull(state.stats)
        assertNotNull(state.loginError)
    }

    private val savedWebhook =
        Webhook(
            url = null,
            hasToken = true,
            headers = listOf(WebhookHeader("X-Api-Key", "", secret = true)),
            project = "Side projects",
        )

    private fun TodoViewModel.settings(): SettingsState.Loaded =
        state.value.settings as SettingsState.Loaded

    private fun TodoViewModel.typeWebhook(change: (WebhookForm) -> WebhookForm) {
        changeWebhook(change(settings().form!!))
    }

    @Test
    fun `Settings shows the saved webhook and usage data in the app instead of sending people to the browser`() {
        repository.webhooks = repository.webhooks.copy(webhook = savedWebhook)
        val viewModel = viewModel()

        viewModel.openSettings()

        assertEquals(listOf("GET webhook", "GET analytics", "GET profile"), repository.calls)
        val settings = viewModel.settings()
        assertEquals(savedWebhook, settings.webhooks.webhook)
        assertEquals(repository.analytics, settings.analytics)
        assertNull(settings.form)
    }

    @Test
    fun `Settings opens on an empty form when there is no webhook yet, so setting one up takes no extra tap`() {
        val viewModel = viewModel()

        viewModel.openSettings()

        assertEquals(WebhookForm.of(null), viewModel.settings().form)
    }

    @Test
    fun `Settings opened while the outline reloads still arrive instead of loading forever`() {
        val viewModel = viewModel()
        repository.gate = CompletableDeferred()
        viewModel.refresh()
        viewModel.openSettings()

        repository.gate!!.complete(Unit)

        assertEquals(
            listOf("GET", "GET icons", "GET webhook", "GET analytics", "GET profile"),
            repository.calls,
        )
        assertTrue(viewModel.state.value.settings is SettingsState.Loaded)
    }

    @Test
    fun `a webhook saved in the app is sent as typed and then shown saved, so the member sees it took`() {
        val viewModel = viewModel()
        viewModel.openSettings()
        viewModel.typeWebhook {
            it.copy(url = "https://example.com/hook", token = "e2e-token", project = "Work")
        }

        viewModel.saveWebhook()

        assertEquals(
            listOf(
                WebhookEdit(
                    "https://example.com/hook",
                    urlSecret = true,
                    token = "e2e-token",
                    headers = emptyList(),
                    project = "Work",
                )
            ),
            repository.savedWebhooks,
        )
        val settings = viewModel.settings()
        assertNull(settings.form)
        assertEquals("Work", settings.webhooks.webhook?.project)
        assertFalse(settings.saving)
    }

    @Test
    fun `a value the server refuses stays in the form with the message under its field, so nothing typed is lost`() {
        val viewModel = viewModel()
        viewModel.openSettings()
        viewModel.typeWebhook { it.copy(url = "ftp://example.com/hook", project = "Work") }
        val typed = viewModel.settings().form
        repository.failure = ApiException.Invalid(mapOf("url" to "Enter an http or https URL"))

        viewModel.saveWebhook()

        val settings = viewModel.settings()
        assertEquals(typed, settings.form)
        assertEquals(mapOf("url" to "Enter an http or https URL"), settings.errors)
        assertFalse(settings.saving)
        assertNull(viewModel.state.value.notice)
    }

    @Test
    fun `a save that fails to reach the server keeps the form and says why, so it can be sent again`() {
        val viewModel = viewModel()
        viewModel.openSettings()
        viewModel.typeWebhook { it.copy(url = "https://example.com/hook", project = "Work") }
        repository.failure = IOException("offline")

        viewModel.saveWebhook()

        val settings = viewModel.settings()
        assertEquals("https://example.com/hook", settings.form?.url)
        assertFalse(settings.saving)
        assertEquals("Can't connect. Check your connection.", viewModel.state.value.notice?.text)
    }

    @Test
    fun `editing starts from the saved webhook, and Cancel goes back to it without saving anything`() {
        repository.webhooks = repository.webhooks.copy(webhook = savedWebhook)
        val viewModel = viewModel()
        viewModel.openSettings()

        viewModel.editWebhook()
        assertEquals(WebhookForm.of(savedWebhook), viewModel.settings().form)
        viewModel.typeWebhook { it.copy(project = "Work") }
        viewModel.cancelWebhook()

        assertNull(viewModel.settings().form)
        assertEquals(savedWebhook, viewModel.settings().webhooks.webhook)
        assertTrue(repository.savedWebhooks.isEmpty())
    }

    @Test
    fun `removing the webhook leaves an empty form, so another can be set up right away`() {
        repository.webhooks = repository.webhooks.copy(webhook = savedWebhook)
        val viewModel = viewModel()
        viewModel.openSettings()
        viewModel.editWebhook()

        viewModel.removeWebhook()

        assertEquals(
            listOf("GET webhook", "GET analytics", "GET profile", "DELETE webhook"),
            repository.calls,
        )
        assertNull(viewModel.settings().webhooks.webhook)
        assertEquals(WebhookForm.of(null), viewModel.settings().form)
    }

    @Test
    fun `turning usage data on is saved for the account and shown on`() {
        val viewModel = viewModel()
        viewModel.openSettings()

        viewModel.setAnalytics(true)

        assertTrue(repository.calls.contains("PUT analytics true"))
        assertTrue(viewModel.settings().analytics.enabled)
        assertFalse(viewModel.settings().analyticsSaving)
    }

    @Test
    fun `usage data that fails to save stays as it was and says so, so the switch never shows a choice the server lacks`() {
        val viewModel = viewModel()
        viewModel.openSettings()
        repository.failure = IOException("offline")

        viewModel.setAnalytics(true)

        val settings = viewModel.settings()
        assertFalse(settings.analytics.enabled)
        assertTrue(settings.analyticsFailed)
        assertFalse(settings.analyticsSaving)
    }

    @Test
    fun `Settings that fail to load say why and load when opened again`() {
        val viewModel = viewModel()
        repository.failure = IOException("offline")
        viewModel.openSettings()
        assertEquals(
            SettingsState.Failed("Can't connect. Check your connection."),
            viewModel.state.value.settings,
        )

        viewModel.openSettings()

        assertTrue(viewModel.state.value.settings is SettingsState.Loaded)
    }

    @Test
    fun `a save answered after leaving Settings does not open the screen again`() {
        val viewModel = viewModel()
        viewModel.openSettings()
        viewModel.typeWebhook { it.copy(url = "https://example.com/hook", project = "Work") }
        repository.gate = CompletableDeferred()
        viewModel.saveWebhook()
        viewModel.closeSettings()

        repository.gate!!.complete(Unit)

        assertNull(viewModel.state.value.settings)
    }

    @Test
    fun `an expired login on Settings returns to the login screen with the reason`() {
        val viewModel = viewModel()
        repository.failure = ApiException.NotSignedIn()

        viewModel.openSettings()

        val state = viewModel.state.value
        assertEquals(AuthState.SignedOut, state.auth)
        assertNull(state.settings)
        assertNotNull(state.loginError)
    }

    private val picture = byteArrayOf(0x52, 0x49, 0x46, 0x46, 1, 2, 3)

    private fun withPicture(name: String? = "Kim") {
        repository.avatars["/api/v1/avatars/1"] = picture
        repository.profile = Profile("family@example.com", name, "/api/v1/avatars/1")
    }

    @Test
    fun `signing in loads the name and picture for the account button, so the member sees whose todos these are`() {
        withPicture()

        val state = viewModel().state.value

        assertEquals("Kim", state.profile?.name)
        assertArrayEquals(picture, state.avatar?.bytes)
    }

    @Test
    fun `a profile that fails to load leaves the generic icon without a message, because the outline still works`() {
        repository.profileFailure = IOException("offline")

        val state = viewModel().state.value

        assertNull(state.profile)
        assertNull(state.avatar)
        assertNull(state.notice)
        assertTrue(state.loaded)
    }

    @Test
    fun `a picture that fails to download still shows the name, so one missing image does not hide the rest`() {
        repository.profile = Profile("family@example.com", "Kim", "/api/v1/avatars/gone")

        val state = viewModel().state.value

        assertEquals("Kim", state.profile?.name)
        assertNull(state.avatar)
    }

    @Test
    fun `a picture already shown is not downloaded again while its URL stays the same, because the server gives a new picture a new URL`() {
        withPicture()
        val viewModel = viewModel()

        viewModel.openSettings()

        assertEquals(listOf("GET webhook", "GET analytics", "GET profile"), repository.calls)
        assertArrayEquals(picture, viewModel.state.value.avatar?.bytes)
    }

    @Test
    fun `a picture changed on another device is downloaded when Settings opens, because its new URL means new bytes`() {
        withPicture()
        val viewModel = viewModel()
        val changed = byteArrayOf(7, 7, 7)
        repository.avatars["/api/v1/avatars/2"] = changed
        repository.profile = repository.profile.copy(avatarUrl = "/api/v1/avatars/2")

        viewModel.openSettings()

        assertTrue(repository.calls.contains("GET /api/v1/avatars/2"))
        assertArrayEquals(changed, viewModel.state.value.avatar?.bytes)
    }

    @Test
    fun `an expired sign-in found while loading the profile returns to the login screen, so the app does not act signed in on a session that is gone`() {
        repository.profileFailure = ApiException.NotSignedIn()

        val state = viewModel().state.value

        assertEquals(AuthState.SignedOut, state.auth)
        assertNotNull(state.loginError)
    }

    @Test
    fun `an expired sign-in found while downloading the picture returns to the login screen instead of only hiding the picture`() {
        withPicture()
        repository.avatarFailure = ApiException.NotSignedIn()

        val state = viewModel().state.value

        assertEquals(AuthState.SignedOut, state.auth)
        assertNotNull(state.loginError)
    }

    @Test
    fun `a profile that fails to load in Settings still shows the webhook and usage data, and the Profile card says why`() {
        repository.webhooks = repository.webhooks.copy(webhook = savedWebhook)
        val viewModel = viewModel()
        repository.profileFailure = IOException("offline")

        viewModel.openSettings()

        val settings = viewModel.settings()
        assertEquals(savedWebhook, settings.webhooks.webhook)
        assertEquals(repository.analytics, settings.analytics)
        assertEquals("Can't connect. Check your connection.", settings.profileProblem)
        assertEquals("", settings.name)
        assertNull(viewModel.state.value.notice)
    }

    @Test
    fun `an expired sign-in found by the Settings profile request returns to the login screen`() {
        val viewModel = viewModel()
        repository.profileFailure = ApiException.NotSignedIn()

        viewModel.openSettings()

        val state = viewModel.state.value
        assertEquals(AuthState.SignedOut, state.auth)
        assertNull(state.settings)
    }

    @Test
    fun `Settings starts the name field from the saved name, so saving without typing keeps it`() {
        withPicture()
        val viewModel = viewModel()

        viewModel.openSettings()

        assertEquals("Kim", viewModel.settings().name)
    }

    @Test
    fun `a saved name is shown as the server keeps it, in the field and the profile at once`() {
        val viewModel = viewModel()
        viewModel.openSettings()
        viewModel.changeName("  Kim  ")

        viewModel.saveName()

        assertTrue(repository.calls.contains("PUT name \"  Kim  \""))
        assertEquals("Kim", viewModel.state.value.profile?.name)
        assertEquals("Kim", viewModel.settings().name)
        assertFalse(viewModel.settings().profileSaving)
    }

    @Test
    fun `a name typed while the save is on its way stays in the field, so the second edit is not lost`() {
        val viewModel = viewModel()
        viewModel.openSettings()
        viewModel.changeName("Kim")
        repository.gate = CompletableDeferred()
        viewModel.saveName()

        viewModel.changeName("Kim Lee")
        repository.gate!!.complete(Unit)

        assertEquals("Kim", viewModel.state.value.profile?.name)
        assertEquals("Kim Lee", viewModel.settings().name)
    }

    @Test
    fun `a name the server refuses stays in the field with the message under it, so nothing typed is lost`() {
        val viewModel = viewModel()
        viewModel.openSettings()
        viewModel.changeName("x".repeat(51))
        repository.failure =
            ApiException.Invalid(mapOf("name" to "The name must be 50 characters or fewer"))

        viewModel.saveName()

        val settings = viewModel.settings()
        assertEquals("x".repeat(51), settings.name)
        assertEquals(
            mapOf("name" to "The name must be 50 characters or fewer"),
            settings.profileErrors,
        )
        assertFalse(settings.profileSaving)
        assertNull(viewModel.state.value.profile?.name)
        assertNull(viewModel.state.value.notice)
    }

    @Test
    fun `an uploaded picture shows at once without downloading it again, because the server keeps the bytes as sent`() {
        val viewModel = viewModel()
        viewModel.openSettings()

        viewModel.uploadAvatar(picture)

        val state = viewModel.state.value
        assertEquals(
            listOf("GET webhook", "GET analytics", "GET profile", "PUT avatar"),
            repository.calls,
        )
        assertEquals("/api/v1/avatars/1", state.avatar?.url)
        assertArrayEquals(picture, state.avatar?.bytes)
        assertEquals("/api/v1/avatars/1", state.profile?.avatarUrl)
        assertFalse(viewModel.settings().profileSaving)
    }

    @Test
    fun `a picture that fails to upload keeps the old one and says why, so it can be tried again`() {
        withPicture()
        val viewModel = viewModel()
        viewModel.openSettings()
        repository.failure = IOException("offline")

        viewModel.uploadAvatar(byteArrayOf(9))

        val state = viewModel.state.value
        assertArrayEquals(picture, state.avatar?.bytes)
        assertEquals("Can't connect. Check your connection.", state.notice?.text)
        assertFalse(viewModel.settings().profileSaving)
    }

    @Test
    fun `a picture the server refuses shows the reason next to the picture instead of a passing message`() {
        val viewModel = viewModel()
        viewModel.openSettings()
        repository.failure =
            ApiException.Invalid(mapOf("image" to "The image must be a PNG, JPEG or WebP file"))

        viewModel.uploadAvatar(byteArrayOf(9))

        assertEquals(
            mapOf("image" to "The image must be a PNG, JPEG or WebP file"),
            viewModel.settings().profileErrors,
        )
        assertNull(viewModel.state.value.notice)
        assertNull(viewModel.state.value.avatar)
    }

    @Test
    fun `a second picture chosen while one is uploading is ignored, so only one upload is on its way at a time`() {
        val viewModel = viewModel()
        viewModel.openSettings()
        repository.gate = CompletableDeferred()

        viewModel.uploadAvatar(picture)
        viewModel.uploadAvatar(byteArrayOf(9))
        viewModel.removeAvatar()
        repository.gate!!.complete(Unit)

        assertEquals(1, repository.calls.count { it == "PUT avatar" })
        assertFalse(repository.calls.contains("DELETE avatar"))
        assertArrayEquals(picture, viewModel.state.value.avatar?.bytes)
    }

    @Test
    fun `removing the picture goes back to the generic icon everywhere`() {
        withPicture()
        val viewModel = viewModel()
        viewModel.openSettings()

        viewModel.removeAvatar()

        assertTrue(repository.calls.contains("DELETE avatar"))
        assertNull(viewModel.state.value.avatar)
        assertNull(viewModel.state.value.profile?.avatarUrl)
        assertEquals("Kim", viewModel.state.value.profile?.name)
    }

    @Test
    fun `a picture the phone cannot read says so without sending anything, and the next upload clears the message`() {
        val viewModel = viewModel()
        viewModel.openSettings()

        viewModel.avatarUnreadable()

        assertTrue(viewModel.settings().imageUnreadable)
        assertEquals(listOf("GET webhook", "GET analytics", "GET profile"), repository.calls)

        viewModel.uploadAvatar(picture)

        assertFalse(viewModel.settings().imageUnreadable)
    }

    @Test
    fun `signing out forgets the name and picture, so the next account does not show them`() {
        withPicture()
        val viewModel = viewModel()

        viewModel.signOut()

        assertNull(viewModel.state.value.profile)
        assertNull(viewModel.state.value.avatar)
    }

    @Test
    fun `opening the app shows the todos saved on the phone while the server is still being checked, so the list never waits for the network`() {
        viewModel()
        backend.connectGate = CompletableDeferred()

        val reopened = viewModel()

        assertEquals(AuthState.Checking, reopened.state.value.auth)
        assertTrue(reopened.state.value.showsOutline)
        assertEquals(original, reopened.outline())
    }

    @Test
    fun `the server's list replaces the saved todos as soon as it arrives, so a change made elsewhere while the app was closed shows without a refresh`() {
        viewModel()
        backend.connectGate = CompletableDeferred()
        val reopened = viewModel()
        repository.todos = listOf(groceries, milk, dentist)

        backend.connectGate!!.complete(Unit)

        assertEquals(listOf("Groceries", "  Milk", "Dentist"), reopened.outline())
        assertTrue(reopened.state.value.loaded)
        assertFalse(reopened.state.value.restored)
    }

    @Test
    fun `the saved todos can only be read until the server's list arrives, so no edit is made to an old copy and then dropped`() {
        viewModel()
        backend.connectGate = CompletableDeferred()
        repository.gate = CompletableDeferred()
        val reopened = viewModel()
        fun edit() {
            reopened.select(2, 4)
            reopened.setTitle(2, "Oat milk")
            reopened.enter(2, 4)
            reopened.toggleCollapsed(1)
            reopened.add()
            reopened.openComments(2)
        }

        edit()
        backend.connectGate!!.complete(Unit)
        assertEquals(AuthState.SignedIn, reopened.state.value.auth)
        edit()

        assertEquals(original, reopened.outline())
        assertNull(reopened.state.value.editing)
        assertNull(reopened.state.value.comments)
        assertFalse(reopened.state.value.canUndo)

        repository.gate!!.complete(Unit)
        reopened.select(2, 4)
        reopened.setTitle(2, "Oat milk")
        reopened.blur(2)

        assertEquals(
            listOf("GET", "GET icons", "GET profile", "PATCH 2 title \"Oat milk\""),
            repository.calls,
        )
    }

    @Test
    fun `saved todos stay readable when the server's list fails to load, so a bad connection leaves something to read and a Retry instead of a spinner`() {
        viewModel()
        repository.failure = IOException("offline")

        val reopened = viewModel()

        assertEquals(original, reopened.outline())
        assertTrue(reopened.state.value.showsOutline)
        assertFalse(reopened.state.value.loaded)
        assertNotNull(reopened.state.value.notice?.retry)
    }

    @Test
    fun `a server that can't be reached is reported instead of leaving the saved todos up as if they were current, and they show again while the next try checks`() {
        viewModel()
        backend.failure = IOException("offline")
        val reopened = viewModel()
        assertEquals(AuthState.Unavailable, reopened.state.value.auth)
        assertFalse(reopened.state.value.showsOutline)
        assertNotNull(reopened.state.value.loginError)

        backend.failure = null
        backend.connectGate = CompletableDeferred()
        reopened.connect()

        assertTrue(reopened.state.value.showsOutline)
        assertEquals(original, reopened.outline())
    }

    @Test
    fun `nothing is drawn until the phone has looked for saved todos, so the sign-in screen never flashes before them`() {
        viewModel()
        cache.gate = CompletableDeferred()

        val reopened = viewModel()
        assertTrue(reopened.state.value.starting)

        cache.gate!!.complete(Unit)
        assertFalse(reopened.state.value.starting)
        assertTrue(reopened.state.value.showsOutline)
    }

    @Test
    fun `a phone with no server yet goes straight to asking for one, since there are no saved todos to wait for`() {
        settings.baseUrl = null

        assertFalse(viewModel().state.value.starting)
    }

    @Test
    fun `a change is saved on the phone only once the server has it, so the next launch never opens on todos the server lost`() {
        val viewModel = viewModel()
        repository.gate = CompletableDeferred()
        viewModel.select(2, 4)
        viewModel.toggleCompleted()
        assertTrue(viewModel.state.value.outline[2]!!.completed)
        assertFalse(cache.outline!![2]!!.completed)

        repository.gate!!.complete(Unit)
        assertTrue(cache.outline!![2]!!.completed)

        val lost = CompletableDeferred<Unit>()
        repository.gate = lost
        viewModel.select(3, 0)
        viewModel.toggleCompleted()
        repository.failure = IOException("offline")
        repository.gate = CompletableDeferred()
        lost.complete(Unit)
        assertTrue(viewModel.state.value.outline[3]!!.completed)
        assertFalse(cache.outline!![3]!!.completed)
    }

    @Test
    fun `todos the locked phone could not save are saved on returning to the app, so the next launch does not open on the list from before the last change`() {
        val viewModel = viewModel()
        cache.locked = true
        viewModel.select(2, 4)
        viewModel.toggleCompleted()
        assertFalse(cache.outline!![2]!!.completed)

        cache.locked = false
        viewModel.onForeground()

        assertTrue(cache.outline!![2]!!.completed)
    }

    @Test
    fun `a row added here is saved under the id the server gave it, so it stays the same row when the server's list replaces the saved one on the next launch`() {
        viewModel().enter(4, 7)
        repository.todos = listOf(groceries, milk, eggs, dentist, Todo(100, null, 2, ""))
        backend.connectGate = CompletableDeferred()

        val reopened = viewModel()
        val saved = reopened.state.value.rows.map { it.key }
        backend.connectGate!!.complete(Unit)

        assertEquals(listOf(1L, 2L, 3L, 4L, 100L), saved)
        assertEquals(saved, reopened.state.value.rows.map { it.key })
    }

    @Test
    fun `signing out asks first, so a stray tap in the account menu keeps the login and the todos`() {
        val viewModel = viewModel()

        viewModel.startSignOut()
        assertTrue(viewModel.state.value.signingOut)
        viewModel.cancelSignOut()

        assertFalse(viewModel.state.value.signingOut)
        assertFalse(backend.loggedOut)
        assertEquals(AuthState.SignedIn, viewModel.state.value.auth)
        assertTrue(viewModel.state.value.rows.isNotEmpty())

        viewModel.startSignOut()
        viewModel.signOut()

        assertFalse(viewModel.state.value.signingOut)
        assertTrue(backend.loggedOut)
        assertEquals(AuthState.SignedOut, viewModel.state.value.auth)
    }

    @Test
    fun `signing out removes the saved todos from the phone, so whoever opens the app next never sees them`() {
        viewModel().signOut()
        backend.connectGate = CompletableDeferred()

        val reopened = viewModel()

        assertFalse(reopened.state.value.showsOutline)
        assertTrue(reopened.state.value.rows.isEmpty())
    }

    @Test
    fun `a sign-in that ran out while the app was closed takes the saved todos off the screen and the phone, so they are not left readable after the sign-in is gone`() {
        viewModel()
        backend.signedIn = false

        val reopened = viewModel()

        assertEquals(AuthState.SignedOut, reopened.state.value.auth)
        assertTrue(reopened.state.value.rows.isEmpty())
        assertNull(cache.outline)
    }

    @Test
    fun `a sign-in that runs out while the app is open removes the saved todos too, so the next launch does not show them before asking to sign in`() {
        val viewModel = viewModel()
        repository.failure = ApiException.NotSignedIn()

        viewModel.refresh()

        assertEquals(AuthState.SignedOut, viewModel.state.value.auth)
        assertNull(cache.outline)
    }

    @Test
    fun `switching to another server removes the todos saved from the old one before its sign-in is deleted, so they are never left on the phone without it`() {
        val viewModel = viewModel()
        viewModel.changeServer()
        backend.logoutGate = CompletableDeferred()

        viewModel.setServer("other.example.com")
        assertNull(cache.outline)

        backend.logoutGate!!.complete(Unit)
        assertEquals("other.example.com", cache.server)
    }

    private fun recentWork(id: Long, minutesAgo: Long = 5) =
        Recent(id, Recent.Kind.Commented, now.minusSeconds(minutesAgo * 60))

    @Test
    fun `jumping to a todo inside a collapsed parent expands it with the same request as expanding by hand, and one Undo folds it back`() {
        repository.todos = listOf(groceries.copy(collapsed = true), milk, eggs, dentist)
        val viewModel = viewModel()
        viewModel.openJump()

        viewModel.jumpTo(3)

        assertEquals(original, viewModel.outline())
        assertEquals(
            listOf("GET recent", "PATCH 1 collapsed false", "GET 3 timeline"),
            repository.calls,
        )

        viewModel.undo()

        assertEquals(listOf("Groceries", "Dentist"), viewModel.outline())
        assertEquals("PATCH 1 collapsed true", repository.calls.last())
    }

    @Test
    fun `jumping to a completed todo while completed todos are hidden shows them as Show completed does, so the todo can be seen`() {
        repository.todos = listOf(groceries, milk, eggs.copy(completedAt = "2026-10-26"), dentist)
        val viewModel = viewModel()
        viewModel.toggleShowCompleted()
        assertEquals(listOf("Groceries", "  Milk", "Dentist"), viewModel.outline())
        viewModel.openJump()

        viewModel.jumpTo(3)

        assertTrue(viewModel.state.value.showCompleted)
        assertTrue(settings.showCompleted)
        assertEquals(original, viewModel.outline())
    }

    @Test
    fun `jumping to an open todo leaves hidden completed todos hidden, since nothing needs showing`() {
        repository.todos = listOf(groceries, milk, eggs.copy(completedAt = "2026-10-26"), dentist)
        val viewModel = viewModel()
        viewModel.toggleShowCompleted()
        viewModel.openJump()

        viewModel.jumpTo(2)

        assertFalse(viewModel.state.value.showCompleted)
    }

    @Test
    fun `a jump closes the search, opens the todo's comments and reveals its row without putting the cursor in it, so no keyboard covers the comments`() {
        val viewModel = viewModel()
        viewModel.openJump()

        viewModel.jumpTo(3)

        val state = viewModel.state.value
        assertNull(state.jumping)
        assertEquals(3L, state.comments?.key)
        assertEquals(3L, state.reveal?.key)
        assertNull(state.editing)
        assertNull(state.caret)
    }

    @Test
    fun `a jump from the trail above the comments switches them to that parent and reveals it`() {
        val viewModel = viewModel()
        viewModel.openComments(2)

        viewModel.jumpTo(1)

        assertEquals(1L, viewModel.comments().key)
        assertEquals(1L, viewModel.state.value.reveal?.key)
    }

    @Test
    fun `a revealed row is shown once, so coming back to the outline later does not scroll to it again`() {
        val viewModel = viewModel()
        viewModel.openJump()
        viewModel.jumpTo(3)
        val reveal = viewModel.state.value.reveal!!

        viewModel.revealShown(reveal)

        assertNull(viewModel.state.value.reveal)
    }

    @Test
    fun `recent work is fetched every time the search opens, showing the last list at once while the new one loads`() {
        repository.recent = listOf(recentWork(2))
        val viewModel = viewModel()
        viewModel.openJump()
        assertEquals(listOf(2L), viewModel.state.value.jumping?.recent?.map { it.id })
        viewModel.closeJump()
        repository.recent = listOf(recentWork(3), recentWork(2, minutesAgo = 9))
        repository.gate = CompletableDeferred()

        viewModel.openJump()
        assertEquals(listOf(2L), viewModel.state.value.jumping?.recent?.map { it.id })

        repository.gate!!.complete(Unit)
        assertEquals(listOf(3L, 2L), viewModel.state.value.jumping?.recent?.map { it.id })
        assertEquals(listOf("GET recent", "GET recent"), repository.calls)
    }

    @Test
    fun `the search opens on open todos only, even after All was chosen last time, so finished ones do not crowd out what is left`() {
        val viewModel = viewModel()
        viewModel.openJump()
        assertEquals(true, viewModel.state.value.jumping?.onlyOpen)

        viewModel.showOnlyOpen(false)
        assertEquals(false, viewModel.state.value.jumping?.onlyOpen)

        viewModel.closeJump()
        viewModel.openJump()
        assertEquals(true, viewModel.state.value.jumping?.onlyOpen)
    }

    @Test
    fun `recent work that fails to load is reported in the search, which still searches comments`() {
        repository.recentFailure = IOException()
        repository.commentHits["eggs"] = listOf(CommentHit(3, "Free range eggs"))
        val viewModel = viewModel()
        viewModel.openJump()

        viewModel.searchComments("eggs")
        dispatcher.scheduler.advanceTimeBy(251)

        val jumping = viewModel.state.value.jumping!!
        assertTrue(jumping.recentFailed)
        assertEquals(Found("eggs", listOf(CommentHit(3, "Free range eggs"))), jumping.found)
        assertNull(viewModel.state.value.notice)
    }

    @Test
    fun `recent work on a todo added on this phone points at its row, though the server knows it by a new id`() {
        val viewModel = viewModel()
        viewModel.enter(4, 7)
        val key = viewModel.caretKey()
        repository.recent = listOf(Recent(100, Recent.Kind.Created, now))

        viewModel.openJump()

        assertEquals(listOf(key), viewModel.state.value.jumping?.recent?.map { it.id })
    }

    @Test
    fun `comments are searched once typing pauses, so the server is asked once for what was typed`() {
        repository.commentHits["milk"] = listOf(CommentHit(2, "Oat milk this time"))
        val viewModel = viewModel()
        viewModel.openJump()
        repository.calls.clear()

        viewModel.searchComments("m")
        viewModel.searchComments("mi")
        viewModel.searchComments(" milk ")
        dispatcher.scheduler.advanceTimeBy(249)
        assertEquals(emptyList<String>(), repository.calls)

        dispatcher.scheduler.advanceTimeBy(2)
        assertEquals(listOf("GET comments matching \"milk\""), repository.calls)
        assertEquals(
            Found("milk", listOf(CommentHit(2, "Oat milk this time"))),
            viewModel.state.value.jumping?.found,
        )
    }

    @Test
    fun `an answer for an earlier query is dropped, so the comments shown always match what is typed now`() {
        repository.commentHits["milk"] = listOf(CommentHit(2, "Oat milk this time"))
        repository.commentHits["milk tea"] = listOf(CommentHit(4, "milk tea after"))
        val viewModel = viewModel()
        viewModel.openJump()
        repository.gate = CompletableDeferred()
        viewModel.searchComments("milk")
        dispatcher.scheduler.advanceTimeBy(251)
        viewModel.searchComments("milk tea")

        repository.gate!!.complete(Unit)
        assertNull(viewModel.state.value.jumping?.found)

        dispatcher.scheduler.advanceTimeBy(251)
        assertEquals(
            Found("milk tea", listOf(CommentHit(4, "milk tea after"))),
            viewModel.state.value.jumping?.found,
        )
    }

    @Test
    fun `a query typed over while an earlier search is still out is never sent, so fast typing does not queue up searches`() {
        val viewModel = viewModel()
        viewModel.openJump()
        repository.calls.clear()
        repository.gate = CompletableDeferred()
        viewModel.searchComments("milk")
        dispatcher.scheduler.advanceTimeBy(251)
        viewModel.searchComments("milk t")
        dispatcher.scheduler.advanceTimeBy(251)
        viewModel.searchComments("milk tea")
        dispatcher.scheduler.advanceTimeBy(251)

        repository.gate!!.complete(Unit)

        assertEquals(
            listOf("GET comments matching \"milk\"", "GET comments matching \"milk tea\""),
            repository.calls,
        )
    }

    @Test
    fun `a search typed and cleared before the pause asks the server nothing`() {
        val viewModel = viewModel()
        viewModel.openJump()
        repository.calls.clear()

        viewModel.searchComments("milk")
        viewModel.searchComments("")
        dispatcher.scheduler.advanceTimeBy(1_000)

        assertEquals(emptyList<String>(), repository.calls)
        assertNull(viewModel.state.value.jumping?.found)
    }

    @Test
    fun `a comment search that fails, as when offline, is kept apart from one that found nothing, so the search never claims no comment matches`() {
        val viewModel = viewModel()
        viewModel.openJump()
        repository.failure = IOException()

        viewModel.searchComments("zebra")
        dispatcher.scheduler.advanceTimeBy(251)

        assertEquals(
            Found("zebra", emptyList(), failed = true),
            viewModel.state.value.jumping?.found,
        )
        assertNull(viewModel.state.value.notice)
    }
}
