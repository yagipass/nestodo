package io.github.yagipass.nestodo

import android.content.SharedPreferences
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.SharedPreferencesMigration
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import io.github.yagipass.nestodo.data.ApiException
import io.github.yagipass.nestodo.data.Backend
import io.github.yagipass.nestodo.data.Capture
import io.github.yagipass.nestodo.data.Connection
import io.github.yagipass.nestodo.data.LoginFlow
import io.github.yagipass.nestodo.data.OutlineCache
import io.github.yagipass.nestodo.data.Screen
import io.github.yagipass.nestodo.data.Settings
import io.github.yagipass.nestodo.data.TodoRepository
import io.github.yagipass.nestodo.domain.Analytics
import io.github.yagipass.nestodo.domain.Appearance
import io.github.yagipass.nestodo.domain.CommentHit
import io.github.yagipass.nestodo.domain.CommentImage
import io.github.yagipass.nestodo.domain.Day
import io.github.yagipass.nestodo.domain.ImageIcon
import io.github.yagipass.nestodo.domain.LinkPreview
import io.github.yagipass.nestodo.domain.MyIcons
import io.github.yagipass.nestodo.domain.Outline
import io.github.yagipass.nestodo.domain.Profile
import io.github.yagipass.nestodo.domain.Recent
import io.github.yagipass.nestodo.domain.TimelineItem
import io.github.yagipass.nestodo.domain.Todo
import io.github.yagipass.nestodo.domain.Webhook
import io.github.yagipass.nestodo.domain.WebhookEdit
import io.github.yagipass.nestodo.domain.Webhooks
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.rules.TemporaryFolder

class FakeRepository(var todos: List<Todo>) : TodoRepository {
    val calls = mutableListOf<String>()
    var days = listOf(Day("2026-10-26", added = 2, completed = 1, open = 3))
    var webhooks = Webhooks(available = true)
    var analytics = Analytics(available = true, enabled = false)
    val savedWebhooks = mutableListOf<WebhookEdit>()
    var profile = Profile("family@example.com")
    var profileFailure: Exception? = null
    var avatarFailure: Exception? = null
    val avatars = mutableMapOf<String, ByteArray>()
    private var nextAvatar = 1
    var icons = listOf<ImageIcon>()
    var iconsFailure: Exception? = null
    val iconImages = mutableMapOf<String, ByteArray>()
    private var nextIcon = 1
    var failure: Exception? = null
    var analyticsFailure: Exception? = null
    var analyticsGate: CompletableDeferred<Unit>? = null
    var gate: CompletableDeferred<Unit>? = null
    val timelines = mutableMapOf<Long, List<TimelineItem>>()
    val commentImages = mutableMapOf<String, ByteArray>()
    var uploadFailure: Exception? = null
    val previews = mutableMapOf<Long, LinkPreview>()
    val previewImages = mutableMapOf<String, ByteArray>()
    var previewFailure: Exception? = null
    var previewGate: CompletableDeferred<Unit>? = null
    var recent = listOf<Recent>()
    var recentFailure: Exception? = null
    val commentHits = mutableMapOf<String, List<CommentHit>>()
    private var nextImage = 1
    private var nextId = 100L
    private var nextComment = 500L

    private suspend fun answer(call: String) {
        calls += call
        gate?.await()
        failure?.let {
            failure = null
            throw it
        }
    }

    private fun find(id: Long) = todos.firstOrNull { it.id == id } ?: Todo(id, title = "")

    override suspend fun list(): List<Todo> {
        answer("GET")
        return todos
    }

    override suspend fun create(title: String, parentId: Long?, index: Int, comment: String): Todo {
        val withComment = if (comment.isEmpty()) "" else " with comment \"$comment\""
        answer("POST \"$title\" under $parentId at $index$withComment")
        return Todo(
            nextId++,
            parentId,
            index,
            title,
            commentCount = if (comment.isEmpty()) 0 else 1,
        )
    }

    override suspend fun rename(id: Long, title: String): Todo {
        answer("PATCH $id title \"$title\"")
        return find(id)
    }

    override suspend fun setCompleted(id: Long, completed: Boolean): Todo {
        answer("PATCH $id completed $completed")
        val changed = if (completed) subtree(id) else generateSequence(id) { find(it).parentId }
        val ids = changed.toSet()
        todos = todos.map {
            when {
                it.id !in ids -> it
                completed -> it.copy(completedAt = it.completedAt ?: "2026-11-13 09:00:00")
                else -> it.copy(completedAt = null)
            }
        }
        val kind =
            if (completed) TimelineItem.Event.Kind.Completed else TimelineItem.Event.Kind.Reopened
        timelines[id] = timelineOf(id) + TimelineItem.Event(kind, POSTED)
        return find(id)
    }

    private fun subtree(id: Long): Sequence<Long> =
        sequenceOf(id) + todos.asSequence().filter { it.parentId == id }.flatMap { subtree(it.id) }

    override suspend fun setCollapsed(id: Long, collapsed: Boolean): Todo {
        answer("PATCH $id collapsed $collapsed")
        return find(id)
    }

    override suspend fun setIcon(id: Long, icon: String?): Todo {
        answer(if (icon == null) "PATCH $id icon null" else "PATCH $id icon \"$icon\"")
        todos = todos.map { if (it.id == id) it.copy(icon = icon) else it }
        return find(id)
    }

    override suspend fun move(id: Long, parentId: Long?, index: Int): Todo {
        answer("PATCH $id under $parentId at $index")
        return find(id)
    }

    override suspend fun delete(id: Long, recursive: Boolean) {
        answer(if (recursive) "DELETE $id with its subtree" else "DELETE $id")
    }

    override suspend fun restore(id: Long, parentId: Long?, index: Int): Todo {
        answer("RESTORE $id under $parentId at $index")
        return find(id)
    }

    private fun timelineOf(id: Long): List<TimelineItem> =
        timelines[id] ?: listOf(TimelineItem.Event(TimelineItem.Event.Kind.Created, POSTED))

    override suspend fun timeline(id: Long): List<TimelineItem> {
        answer("GET $id timeline")
        return timelineOf(id)
    }

    override suspend fun comment(
        todoId: Long,
        body: String,
        images: List<String>,
    ): TimelineItem.Comment {
        val pictured = if (images.isEmpty()) "" else " with images $images"
        answer("POST comment on $todoId \"$body\"$pictured")
        val comment =
            TimelineItem.Comment(
                nextComment++,
                body,
                at = POSTED,
                images = images.map { CommentImage(it, commentImageUrl(it)) },
            )
        timelines[todoId] = timelineOf(todoId) + comment
        return comment
    }

    override suspend fun addCommentImage(image: ByteArray): CommentImage {
        answer("POST comment image")
        uploadFailure?.let {
            uploadFailure = null
            throw it
        }
        val picture = commentPicture("%012d".format(nextImage++))
        commentImages[picture.url] = image
        return picture
    }

    override suspend fun commentImage(url: String): ByteArray {
        answer("GET $url")
        return commentImages[url] ?: throw ApiException.Server(404)
    }

    override suspend fun editComment(id: Long, body: String): TimelineItem.Comment {
        answer("PATCH comment $id \"$body\"")
        val images =
            timelines.values
                .flatten()
                .filterIsInstance<TimelineItem.Comment>()
                .firstOrNull { it.id == id }
                ?.images
                .orEmpty()
        val comment =
            TimelineItem.Comment(id, body, at = POSTED, editedAt = POSTED, images = images)
        timelines.replaceAll { _, items ->
            items.map { if (it is TimelineItem.Comment && it.id == id) comment else it }
        }
        return comment
    }

    override suspend fun deleteComment(id: Long) {
        answer("DELETE comment $id")
        timelines.replaceAll { _, items ->
            items.filterNot { it is TimelineItem.Comment && it.id == id }
        }
    }

    override suspend fun linkPreview(commentId: Long): LinkPreview? {
        answer("GET comment $commentId link preview")
        previewGate?.await()
        previewFailure?.let { throw it }
        return previews[commentId]
    }

    override suspend fun linkPreviewImage(url: String): ByteArray {
        answer("GET $url")
        return previewImages[url] ?: throw ApiException.Server(404)
    }

    override suspend fun stats(timeZone: String): List<Day> {
        answer("GET stats in $timeZone")
        return days
    }

    override suspend fun recent(): List<Recent> {
        answer("GET recent")
        recentFailure?.let { throw it }
        return recent
    }

    override suspend fun searchComments(query: String): List<CommentHit> {
        answer("GET comments matching \"$query\"")
        return commentHits[query].orEmpty()
    }

    override suspend fun webhooks(): Webhooks {
        answer("GET webhook")
        return webhooks
    }

    override suspend fun saveWebhook(edit: WebhookEdit): Webhooks {
        answer("PUT webhook")
        savedWebhooks += edit
        val webhook =
            Webhook(
                url = edit.url.takeUnless { edit.urlSecret },
                hasToken = !edit.token.isNullOrEmpty(),
                headers = edit.headers.map { if (it.secret) it.copy(value = "") else it },
                project = edit.project,
            )
        webhooks = webhooks.copy(webhook = webhook)
        return webhooks
    }

    override suspend fun removeWebhook() {
        answer("DELETE webhook")
        webhooks = webhooks.copy(webhook = null)
    }

    override suspend fun analytics(): Analytics {
        answer("GET analytics")
        analyticsGate?.await()
        analyticsFailure?.let { throw it }
        return analytics
    }

    override suspend fun setAnalytics(enabled: Boolean): Boolean {
        answer("PUT analytics $enabled")
        analytics = analytics.copy(enabled = enabled)
        return enabled
    }

    override suspend fun profile(): Profile {
        answer("GET profile")
        profileFailure?.let { throw it }
        return profile
    }

    override suspend fun saveName(name: String): Profile {
        answer("PUT name \"$name\"")
        profile = profile.copy(name = name.trim().ifEmpty { null })
        return profile
    }

    override suspend fun saveAvatar(image: ByteArray): Profile {
        answer("PUT avatar")
        val url = "/api/v1/avatars/${nextAvatar++}"
        avatars[url] = image
        profile = profile.copy(avatarUrl = url)
        return profile
    }

    override suspend fun removeAvatar() {
        answer("DELETE avatar")
        profile = profile.copy(avatarUrl = null)
    }

    override suspend fun avatar(url: String): ByteArray {
        answer("GET $url")
        avatarFailure?.let { throw it }
        return avatars[url] ?: throw ApiException.Server(404)
    }

    override suspend fun icons(): List<ImageIcon> {
        answer("GET icons")
        iconsFailure?.let { throw it }
        return icons
    }

    override suspend fun addIcon(name: String, image: ByteArray): ImageIcon {
        answer("POST icon \"$name\"")
        val icon = imageIcon("%012d".format(nextIcon++), name)
        icons = icons + icon
        iconImages[icon.url] = image
        return icon
    }

    override suspend fun renameIcon(id: String, name: String): ImageIcon {
        answer("PATCH icon $id \"$name\"")
        val icon = icons.firstOrNull { it.id == id } ?: throw ApiException.Server(404)
        val renamed = icon.copy(name = name)
        icons = icons.map { if (it.id == id) renamed else it }
        return renamed
    }

    override suspend fun deleteIcon(id: String) {
        answer("DELETE icon $id")
        val icon = icons.firstOrNull { it.id == id } ?: throw ApiException.Server(404)
        icons = icons - icon
        todos = todos.map { if (it.icon == icon.value) it.copy(icon = null) else it }
    }

    override suspend fun iconImage(url: String): ByteArray {
        answer("GET $url")
        return iconImages[url] ?: throw ApiException.Server(404)
    }
}

fun imageIcon(serial: String, name: String): ImageIcon {
    val id = "00000000-0000-4000-8000-$serial"
    return ImageIcon(id, name, "/api/v1/icons/$id/image")
}

fun commentImageUrl(id: String) = "/api/v1/comment-images/$id"

fun linkPreviewImageUrl(serial: String) =
    "/api/v1/link-preview-images/00000000-0000-4000-a000-$serial"

fun commentPicture(serial: String): CommentImage {
    val id = "00000000-0000-4000-9000-$serial"
    return CommentImage(id, commentImageUrl(id))
}

val POSTED: Instant = Instant.parse("2026-11-16T02:19:55Z")

class FakeBackend(private val repository: TodoRepository, var signedIn: Boolean = true) : Backend {
    var failure: Exception? = null
    var loggedOut = false
    var connectGate: CompletableDeferred<Unit>? = null
    var logoutGate: CompletableDeferred<Unit>? = null

    override suspend fun connect(): Connection {
        connectGate?.await()
        failure?.let { throw it }
        return if (signedIn) Connection.Ready(repository, "family@example.com")
        else Connection.SignedOut
    }

    override suspend fun startLogin(): LoginFlow = error("not used")

    override suspend fun logout() {
        logoutGate?.await()
        loggedOut = true
    }
}

class FakeSettings : Settings {
    var baseUrl: HttpUrl? = "https://nestodo.example.com/".toHttpUrl()
    var baseUrlFailure: IOException? = null
    var showCompleted = true
    var shareParent: Long? = null
    var analyticsId: String? = null
    var appearance = Appearance.System

    override suspend fun baseUrl() = baseUrl

    override suspend fun setBaseUrl(value: HttpUrl?) {
        baseUrlFailure?.let { throw it }
        baseUrl = value
    }

    override suspend fun showCompleted() = showCompleted

    override suspend fun setShowCompleted(value: Boolean) {
        showCompleted = value
    }

    override suspend fun shareParent() = shareParent

    override suspend fun setShareParent(value: Long?) {
        shareParent = value
    }

    override suspend fun analyticsId() = analyticsId

    override suspend fun setAnalyticsId(value: String?) {
        analyticsId = value
    }

    override suspend fun appearance() = appearance

    override suspend fun setAppearance(value: Appearance) {
        appearance = value
    }
}

class FakeOutlineCache : OutlineCache {
    var server: String? = null
    var outline: Outline? = null
    var iconServer: String? = null
    var icons: MyIcons? = null
    var locked = false
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun load(server: String): Outline? {
        gate?.await()
        return outline.takeIf { this.server == server }
    }

    override suspend fun save(server: String, outline: Outline): Boolean {
        if (locked) return false
        this.server = server
        this.outline = outline
        return true
    }

    override suspend fun loadIcons(server: String): MyIcons? = icons.takeIf { iconServer == server }

    override suspend fun saveIcons(server: String, icons: MyIcons): Boolean {
        if (locked) return false
        iconServer = server
        this.icons = icons
        return true
    }

    override suspend fun clear() {
        server = null
        outline = null
        iconServer = null
        icons = null
    }
}

class RecordingCapture : Capture {
    data class Sent(val token: String, val distinctId: String, val screen: Screen)

    val sent = mutableListOf<Sent>()

    override suspend fun screen(token: String, distinctId: String, screen: Screen) {
        sent += Sent(token, distinctId, screen)
    }
}

fun TestScope.preferenceStore(
    folder: TemporaryFolder,
    legacy: SharedPreferences? = null,
    name: String = "test",
): DataStore<Preferences> =
    PreferenceDataStoreFactory.create(
        migrations = listOfNotNull(legacy?.let { prefs -> SharedPreferencesMigration({ prefs }) }),
        scope = backgroundScope,
    ) {
        folder.root.resolve("$name.preferences_pb")
    }

class MemoryPreferences(vararg saved: Pair<String, Any>) : SharedPreferences {
    private val values = mutableMapOf<String, Any?>(*saved)

    override fun getAll(): Map<String, *> = values.toMap()

    override fun contains(key: String) = key in values

    override fun edit(): SharedPreferences.Editor = Editor()

    override fun getString(key: String, defValue: String?) = error("not used")

    override fun getStringSet(key: String, defValues: Set<String>?) = error("not used")

    override fun getInt(key: String, defValue: Int) = error("not used")

    override fun getLong(key: String, defValue: Long) = error("not used")

    override fun getFloat(key: String, defValue: Float) = error("not used")

    override fun getBoolean(key: String, defValue: Boolean) = error("not used")

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener
    ) = error("not used")

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener
    ) = error("not used")

    private inner class Editor : SharedPreferences.Editor {
        private val changes = mutableListOf<(MutableMap<String, Any?>) -> Unit>()

        override fun remove(key: String): SharedPreferences.Editor {
            changes += { it.remove(key) }
            return this
        }

        override fun clear(): SharedPreferences.Editor {
            changes += { it.clear() }
            return this
        }

        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            changes.forEach { it(values) }
            changes.clear()
        }

        override fun putString(key: String, value: String?) = error("not used")

        override fun putStringSet(key: String, values: Set<String>?) = error("not used")

        override fun putInt(key: String, value: Int) = error("not used")

        override fun putLong(key: String, value: Long) = error("not used")

        override fun putFloat(key: String, value: Float) = error("not used")

        override fun putBoolean(key: String, value: Boolean) = error("not used")
    }
}
