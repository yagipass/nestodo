package io.github.yagipass.nestodo.data

import io.github.yagipass.nestodo.domain.Analytics
import io.github.yagipass.nestodo.domain.CommentHit
import io.github.yagipass.nestodo.domain.CommentImage
import io.github.yagipass.nestodo.domain.Day
import io.github.yagipass.nestodo.domain.LinkPreview
import io.github.yagipass.nestodo.domain.Profile
import io.github.yagipass.nestodo.domain.Recent
import io.github.yagipass.nestodo.domain.TimelineItem
import io.github.yagipass.nestodo.domain.Todo
import io.github.yagipass.nestodo.domain.Via
import io.github.yagipass.nestodo.domain.Webhook
import io.github.yagipass.nestodo.domain.WebhookEdit
import io.github.yagipass.nestodo.domain.WebhookHeader
import io.github.yagipass.nestodo.domain.Webhooks
import java.time.Instant
import java.util.Base64
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

suspend inline fun <reified T : Throwable> failsWith(block: suspend () -> Unit): T {
    try {
        block()
    } catch (e: Throwable) {
        if (e is T) return e
        throw e
    }
    throw AssertionError("expected ${T::class.simpleName} to be thrown")
}

class TodoApiTest {
    private val server = MockWebServer()
    private val http = OkHttpClient.Builder().followRedirects(false).build()
    private val todoJson =
        """{"id":3,"parentId":1,"position":0,"title":"buy milk","completedAt":null,"collapsed":false}"""

    private class FakeCredentials(
        private val host: String,
        var token: String,
        private val renewed: String?,
    ) : Credentials {
        var refreshes = 0

        override fun tokenFor(url: HttpUrl): String? = token.takeIf { url.host == host }

        override suspend fun refresh(rejected: String?): Boolean {
            refreshes += 1
            token = renewed ?: return false
            return true
        }
    }

    @Before fun start() = server.start()

    @After fun stop() = server.close()

    private fun respond(code: Int, body: String = "", vararg headers: Pair<String, String>) {
        server.enqueue(
            MockResponse.Builder()
                .code(code)
                .body(body)
                .apply { headers.forEach { (name, value) -> addHeader(name, value) } }
                .build()
        )
    }

    private fun api(credentials: Credentials? = null) = TodoApi(http, server.url("/"), credentials)

    private fun RecordedRequest.json(): JsonObject =
        Json.parseToJsonElement(body!!.utf8()) as JsonObject

    @Test
    fun `a new row is created under its parent at its index so it appears where Enter was pressed`() =
        runTest {
            respond(201, """{"todo":$todoJson}""")
            assertEquals(3L, api().create("", parentId = 1, index = 2).id)
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/todos", request.url.encodedPath)
            assertEquals(
                Json.parseToJsonElement("""{"title":"","parentId":1,"index":2}"""),
                request.json(),
            )
        }

    @Test
    fun `a shared todo is created with its first comment in one request so it never exists without it`() =
        runTest {
            respond(201, """{"todo":$todoJson}""")
            api().create("Pancakes", parentId = null, index = 0, comment = "Serves 4")
            assertEquals(
                Json.parseToJsonElement(
                    """{"title":"Pancakes","parentId":null,"index":0,"comment":"Serves 4"}"""
                ),
                server.takeRequest().json(),
            )
        }

    @Test
    fun `a todo created with a blank comment sends none, because the server refuses a blank comment and would lose the todo`() =
        runTest {
            respond(201, """{"todo":$todoJson}""")
            api().create("Pancakes", parentId = null, index = 0, comment = " \n ")
            assertEquals(
                Json.parseToJsonElement("""{"title":"Pancakes","parentId":null,"index":0}"""),
                server.takeRequest().json(),
            )
        }

    @Test
    fun `moving a row to the top level sends an explicit null parent because a missing parentId keeps the old one`() =
        runTest {
            respond(200, """{"todo":$todoJson}""")
            api().move(3, parentId = null, index = 1)
            val request = server.takeRequest()
            assertEquals("PATCH", request.method)
            assertEquals("/api/v1/todos/3", request.url.encodedPath)
            assertEquals(
                Json.parseToJsonElement("""{"parentId":null,"index":1}"""),
                request.json(),
            )
        }

    @Test
    fun `checking, folding and renaming send only their own field so they cannot undo an edit made on another device`() =
        runTest {
            repeat(3) { respond(200, """{"todo":$todoJson}""") }
            api().setCompleted(3, true)
            api().setCollapsed(3, true)
            api().rename(3, "oat milk")
            assertEquals(mapOf("completed" to JsonPrimitive(true)), server.takeRequest().json())
            assertEquals(mapOf("collapsed" to JsonPrimitive(true)), server.takeRequest().json())
            assertEquals(mapOf("title" to JsonPrimitive("oat milk")), server.takeRequest().json())
        }

    @Test
    fun `setting an icon sends only the icon, so it cannot undo an edit made on another device`() =
        runTest {
            respond(200, """{"todo":$todoJson}""")
            api().setIcon(3, "\uD83D\uDED2")
            val request = server.takeRequest()
            assertEquals("PATCH /api/v1/todos/3", "${request.method} ${request.url.encodedPath}")
            assertEquals(mapOf("icon" to JsonPrimitive("\uD83D\uDED2")), request.json())
        }

    @Test
    fun `removing an icon sends an explicit null, because a PATCH without the icon keeps the old one`() =
        runTest {
            respond(200, """{"todo":$todoJson}""")
            api().setIcon(3, null)
            assertEquals(mapOf("icon" to JsonNull), server.takeRequest().json())
        }

    @Test
    fun `a todo's icon is read from the server, and a todo from a server without icons has none`() =
        runTest {
            respond(
                200,
                """{"todos":[
                    {"id":1,"parentId":null,"position":0,"title":"milk","completedAt":null,"collapsed":false,"icon":"\uD83E\uDD5B"},
                    {"id":2,"parentId":null,"position":1,"title":"bank","completedAt":null,"collapsed":false,"icon":"line:bank"},
                    {"id":3,"parentId":null,"position":2,"title":"eggs","completedAt":null,"collapsed":false,"icon":null},
                    {"id":4,"parentId":null,"position":3,"title":"tax","completedAt":null,"collapsed":false}
                ]}""",
            )
            assertEquals(
                listOf("\uD83E\uDD5B", "line:bank", null, null),
                api().list().map { it.icon },
            )
        }

    @Test
    fun `a todo's comment count is read from the server, and a todo sent without one counts none`() =
        runTest {
            respond(
                200,
                """{"todos":[
                    {"id":1,"parentId":null,"position":0,"title":"milk","completedAt":null,"collapsed":false,"commentCount":2},
                    {"id":2,"parentId":null,"position":1,"title":"eggs","completedAt":null,"collapsed":false}
                ]}""",
            )
            assertEquals(listOf(2, 0), api().list().map { it.commentCount })
        }

    @Test
    fun `a deleted todo is brought back by its id at the place it was, so it returns with the same id and its comments`() =
        runTest {
            respond(200, """{"todo":$todoJson}""")
            assertEquals(3L, api().restore(3, parentId = null, index = 2).id)
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/todos/3/restore", request.url.encodedPath)
            assertEquals(
                Json.parseToJsonElement("""{"parentId":null,"index":2}"""),
                request.json(),
            )
        }

    @Test
    fun `the log is read oldest first, with times sent with or without milliseconds, since the server sends both`() =
        runTest {
            respond(
                200,
                """{"items":[
                    {"type":"event","kind":"created","at":"2026-11-16T02:19:55Z"},
                    {"type":"comment","id":7,"body":"Called\nthem","via":"mcp","at":"2026-11-16T02:20:01.282Z","editedAt":null},
                    {"type":"comment","id":8,"body":"Booked","via":"app","at":"2026-11-16T03:00:00Z","editedAt":"2026-11-16T03:05:00.5Z"},
                    {"type":"event","kind":"completed","at":"2026-11-16T03:10:00.000Z"}
                ]}""",
            )
            assertEquals(
                listOf(
                    TimelineItem.Event(
                        TimelineItem.Event.Kind.Created,
                        Instant.parse("2026-11-16T02:19:55Z"),
                    ),
                    TimelineItem.Comment(
                        7,
                        "Called\nthem",
                        Via.Mcp,
                        Instant.parse("2026-11-16T02:20:01.282Z"),
                    ),
                    TimelineItem.Comment(
                        8,
                        "Booked",
                        Via.App,
                        Instant.parse("2026-11-16T03:00:00Z"),
                        Instant.parse("2026-11-16T03:05:00.500Z"),
                    ),
                    TimelineItem.Event(
                        TimelineItem.Event.Kind.Completed,
                        Instant.parse("2026-11-16T03:10:00Z"),
                    ),
                ),
                api().timeline(3),
            )
            assertEquals("/api/v1/todos/3/timeline", server.takeRequest().url.encodedPath)
        }

    @Test
    fun `a log with a time the phone cannot read is reported as a server error instead of crashing the app`() =
        runTest {
            respond(
                200,
                """{"items":[{"type":"event","kind":"created","at":"2026-11-16 02:19:55"}]}""",
            )
            failsWith<ApiException.Server> { api().timeline(3) }
        }

    @Test
    fun `a comment is posted to its todo and edited and deleted by its own id, so a comment never lands on the wrong todo`() =
        runTest {
            val comment =
                """{"id":7,"body":"Called them","via":"app","at":"2026-11-16T02:20:01Z","editedAt":null}"""
            respond(201, """{"comment":$comment}""")
            respond(200, """{"comment":${comment.replace("null", "\"2026-11-16T02:21:00Z\"")}}""")
            respond(204)

            assertEquals(7L, api().comment(3, "Called them").id)
            assertEquals(
                Instant.parse("2026-11-16T02:21:00Z"),
                api().editComment(7, "Called them twice").editedAt,
            )
            api().deleteComment(7)

            val posted = server.takeRequest()
            assertEquals(
                "POST /api/v1/todos/3/comments",
                "${posted.method} ${posted.url.encodedPath}",
            )
            assertEquals(
                Json.parseToJsonElement("""{"body":"Called them","images":[]}"""),
                posted.json(),
            )
            val edited = server.takeRequest()
            assertEquals("PATCH /api/v1/comments/7", "${edited.method} ${edited.url.encodedPath}")
            assertEquals(mapOf("body" to JsonPrimitive("Called them twice")), edited.json())
            val deleted = server.takeRequest()
            assertEquals(
                "DELETE /api/v1/comments/7",
                "${deleted.method} ${deleted.url.encodedPath}",
            )
        }

    @Test
    fun `a picture is uploaded on its own as base64 JSON and then posted with the comment by id, in the order chosen`() =
        runTest {
            val image = byteArrayOf(0x52, 0x49, 0x46, 0x46, -5, -1, 0x00, 0x3e)
            val first = CommentImage("a1", "/api/v1/comment-images/a1")
            respond(201, """{"image":{"id":"a1","url":"/api/v1/comment-images/a1"}}""")
            respond(
                201,
                """{"comment":{"id":7,"body":"","via":"app","at":"2026-11-16T02:20:01Z","editedAt":null,"images":[
                    {"id":"b2","url":"/api/v1/comment-images/b2"},{"id":"a1","url":"/api/v1/comment-images/a1"}
                ]}}""",
            )

            assertEquals(first, api().addCommentImage(image))
            val posted = api().comment(3, "", listOf("b2", "a1"))

            assertEquals(
                listOf(CommentImage("b2", "/api/v1/comment-images/b2"), first),
                posted.images,
            )
            val uploaded = server.takeRequest()
            assertEquals(
                "POST /api/v1/comment-images",
                "${uploaded.method} ${uploaded.url.encodedPath}",
            )
            assertEquals(
                Json.parseToJsonElement(
                    """{"image":"${Base64.getEncoder().encodeToString(image)}"}"""
                ),
                uploaded.json(),
            )
            assertEquals(
                Json.parseToJsonElement("""{"body":"","images":["b2","a1"]}"""),
                server.takeRequest().json(),
            )
        }

    @Test
    fun `a comment sent without pictures, as an older server sends it, reads as having none`() =
        runTest {
            respond(
                200,
                """{"items":[{"type":"comment","id":7,"body":"Called","via":"app","at":"2026-11-16T02:20:01Z","editedAt":null}]}""",
            )
            assertEquals(
                emptyList<CommentImage>(),
                (api().timeline(3).single() as TimelineItem.Comment).images,
            )
        }

    @Test
    fun `a refused picture keeps the server's reason, so the member reads why it was not added`() =
        runTest {
            respond(
                400,
                """{"error":"Validation failed","issues":[{"slot":"body","issues":[{"message":"The image must be 2048 KB or smaller","path":"image"}]}]}""",
            )
            val refused = failsWith<ApiException.Invalid> { api().addCommentImage(byteArrayOf(1)) }
            assertEquals(mapOf("image" to "The image must be 2048 KB or smaller"), refused.fields)
        }

    @Test
    fun `a comment picture is downloaded with the Access token, and nothing outside the comment pictures is requested`() =
        runTest {
            val image = byteArrayOf(0x52, 0x49, 0x46, 0x46, 0x00, -1, 0x0a)
            server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(image)).build())
            val credentials = FakeCredentials(server.hostName, "app-token", null)

            assertArrayEquals(image, api(credentials).commentImage("/api/v1/comment-images/a1"))
            failsWith<IllegalArgumentException> {
                api(credentials).commentImage("/api/v1/comment-images/../todos")
            }
            failsWith<IllegalArgumentException> {
                api(credentials)
                    .commentImage("https://elsewhere.example.com/api/v1/comment-images/a1")
            }

            val request = server.takeRequest()
            assertEquals("/api/v1/comment-images/a1", request.url.encodedPath)
            assertEquals("app-token", request.headers["cf-access-token"])
            assertEquals(1, server.requestCount)
        }

    @Test
    fun `a comment's card is read with the page title as plain text and the server's picture address, and a comment with no card reads as none`() =
        runTest {
            val picture = "/api/v1/link-preview-images/0b6f5d3e-0000-4000-8000-000000000001"
            respond(
                200,
                """{"preview":{"url":"https://example.com/pancakes","title":"Fluffy <b>pancakes</b>","image":"$picture"}}""",
            )
            respond(
                200,
                """{"preview":{"url":"https://example.com/","title":"Example","image":null}}""",
            )
            respond(200, """{"preview":null}""")
            val credentials = FakeCredentials(server.hostName, "app-token", null)

            assertEquals(
                LinkPreview("https://example.com/pancakes", "Fluffy <b>pancakes</b>", picture),
                api(credentials).linkPreview(7),
            )
            assertEquals(
                LinkPreview("https://example.com/", "Example", null),
                api(credentials).linkPreview(8),
            )
            assertNull(api(credentials).linkPreview(9))

            val asked = server.takeRequest()
            assertEquals(
                "GET /api/v1/comments/7/link-preview",
                "${asked.method} ${asked.url.encodedPath}",
            )
            assertEquals("app-token", asked.headers["cf-access-token"])
            assertEquals("/api/v1/comments/8/link-preview", server.takeRequest().url.encodedPath)
        }

    @Test
    fun `an older server's 404 and an answer the app cannot read are errors rather than no card, so they are not remembered as a comment without one`() =
        runTest {
            respond(404, """{"error":"not_found","message":"Not found"}""")
            respond(200, "<html>Not found</html>")

            assertEquals(7L, failsWith<ApiException.NotFound> { api().linkPreview(7) }.id)
            failsWith<ApiException.Server> { api().linkPreview(7) }
        }

    @Test
    fun `a card whose address is not https is dropped, so tapping a card can only ever open a web page`() =
        runTest {
            respond(
                200,
                """{"preview":{"url":"http://example.com/","title":"Plain","image":null}}""",
            )
            respond(
                200,
                """{"preview":{"url":"intent://scan/#Intent;scheme=zxing;end","title":"Scan","image":null}}""",
            )

            assertNull(api().linkPreview(7))
            assertNull(api().linkPreview(8))
        }

    @Test
    fun `a card's picture is downloaded from the server with the Access token, and nothing off the server or outside the card pictures is requested`() =
        runTest {
            val image = byteArrayOf(-1, -40, -1, -32, 0x00, 0x10)
            val picture = "/api/v1/link-preview-images/0b6f5d3e-0000-4000-8000-000000000001"
            server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(image)).build())
            val credentials = FakeCredentials(server.hostName, "app-token", null)

            assertArrayEquals(image, api(credentials).linkPreviewImage(picture))
            failsWith<IllegalArgumentException> {
                api(credentials).linkPreviewImage("https://example.com/pancakes.jpg")
            }
            failsWith<IllegalArgumentException> {
                api(credentials).linkPreviewImage("https://elsewhere.example.com$picture")
            }
            failsWith<IllegalArgumentException> {
                api(credentials).linkPreviewImage("/api/v1/link-preview-images/../todos")
            }
            failsWith<IllegalArgumentException> {
                api(credentials).linkPreviewImage("/api/v1/comment-images/a1")
            }

            val request = server.takeRequest()
            assertEquals(picture, request.url.encodedPath)
            assertEquals("app-token", request.headers["cf-access-token"])
            assertEquals(1, server.requestCount)
        }

    @Test
    fun `a comment already deleted elsewhere is reported as not found, so deleting it again can count as done`() =
        runTest {
            respond(404, """{"error":"not_found","message":"Comment not found"}""")
            assertEquals(7L, failsWith<ApiException.NotFound> { api().deleteComment(7) }.id)
        }

    @Test
    fun `deleting a row never asks for its subtree, so the server refuses if it gained children elsewhere`() =
        runTest {
            respond(204)
            api().delete(3, recursive = false)
            val request = server.takeRequest()
            assertEquals("DELETE", request.method)
            assertEquals("/api/v1/todos/3", request.url.encodedPath)
            assertNull(request.url.query)
        }

    @Test
    fun `deleting a row with its subtree asks for it, because the server refuses to delete a todo with children otherwise`() =
        runTest {
            respond(204)
            api().delete(3, recursive = true)
            val request = server.takeRequest()
            assertEquals("DELETE", request.method)
            assertEquals("/api/v1/todos/3", request.url.encodedPath)
            assertEquals("recursive=true", request.url.query)
        }

    @Test
    fun `the outline fields are read from the server so the tree can be rebuilt`() = runTest {
        respond(
            200,
            """{"todos":[
                {"id":1,"parentId":null,"position":0,"title":"home","completedAt":null,"collapsed":true},
                {"id":2,"parentId":1,"position":0,"title":"milk","completedAt":"2026-10-23 09:00:00","collapsed":false}
            ]}""",
        )
        assertEquals(
            listOf(
                Todo(1, null, 0, "home", null, collapsed = true),
                Todo(2, 1, 0, "milk", "2026-10-23 09:00:00", collapsed = false),
            ),
            api().list(),
        )
    }

    @Test
    fun `stats are asked for in the phone's time zone so each day matches the phone's calendar`() =
        runTest {
            respond(
                200,
                """{"timeZone":"Etc/GMT+12","days":[
                    {"date":"2026-10-25","added":2,"completed":1,"open":4},
                    {"date":"2026-10-26","added":0,"completed":3,"open":1}
                ]}""",
            )
            assertEquals(
                listOf(Day("2026-10-25", 2, 1, 4), Day("2026-10-26", 0, 3, 1)),
                api().stats("Etc/GMT+12"),
            )
            val request = server.takeRequest()
            assertEquals("/api/v1/stats", request.url.encodedPath)
            assertEquals("Etc/GMT+12", request.url.queryParameter("tz"))
        }

    @Test
    fun `recent work is read with what was done, when and whether Claude did it, at the server's default length`() =
        runTest {
            respond(
                200,
                """{"items":[
                    {"id":12,"kind":"commented","at":"2026-12-10T05:32:10.120Z","via":"mcp"},
                    {"id":7,"kind":"comment_edited","at":"2026-12-10T04:00:00Z","via":"app"},
                    {"id":3,"kind":"renamed","at":"2026-12-09T03:30:00Z","via":null},
                    {"id":4,"kind":"created","at":"2026-12-08T03:30:00Z","via":null},
                    {"id":5,"kind":"completed","at":"2026-12-07T03:30:00Z","via":null},
                    {"id":6,"kind":"reopened","at":"2026-12-06T03:30:00Z","via":null}
                ]}""",
            )
            assertEquals(
                listOf(
                    Recent(
                        12,
                        Recent.Kind.Commented,
                        Instant.parse("2026-12-10T05:32:10.120Z"),
                        Via.Mcp,
                    ),
                    Recent(
                        7,
                        Recent.Kind.CommentEdited,
                        Instant.parse("2026-12-10T04:00:00Z"),
                        Via.App,
                    ),
                    Recent(3, Recent.Kind.Renamed, Instant.parse("2026-12-09T03:30:00Z")),
                    Recent(4, Recent.Kind.Created, Instant.parse("2026-12-08T03:30:00Z")),
                    Recent(5, Recent.Kind.Completed, Instant.parse("2026-12-07T03:30:00Z")),
                    Recent(6, Recent.Kind.Reopened, Instant.parse("2026-12-06T03:30:00Z")),
                ),
                api().recent(),
            )
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/api/v1/recent", request.url.encodedPath)
            assertNull(request.url.query)
        }

    @Test
    fun `comments are searched for the whole text typed, so words with spaces or an ampersand are matched as one phrase`() =
        runTest {
            respond(200, """{"todos":[{"id":12,"comment":"Ordered milk & tea for Friday"}]}""")
            assertEquals(
                listOf(CommentHit(12, "Ordered milk & tea for Friday")),
                api().searchComments("milk & tea"),
            )
            val request = server.takeRequest()
            assertEquals("/api/v1/search", request.url.encodedPath)
            assertEquals("milk & tea", request.url.queryParameter("q"))
        }

    @Test
    fun `requests carry the Access token and no Origin header because the server rejects cross-origin writes`() =
        runTest {
            respond(201, """{"todo":$todoJson}""")
            api(FakeCredentials(server.hostName, "app-token", null)).create("buy milk", null, 0)
            val request = server.takeRequest()
            assertEquals("app-token", request.headers["cf-access-token"])
            assertNull(request.headers["Origin"])
        }

    @Test
    fun `an expired Access token is renewed once and the request is retried with the new token`() =
        runTest {
            respond(401)
            respond(200, """{"todos":[$todoJson]}""")
            val credentials = FakeCredentials(server.hostName, "old", "new")
            assertEquals(listOf(3L), api(credentials).list().map { it.id })
            assertEquals("old", server.takeRequest().headers["cf-access-token"])
            assertEquals("new", server.takeRequest().headers["cf-access-token"])
            assertEquals(1, credentials.refreshes)
        }

    @Test
    fun `a request still rejected after renewing asks the user to sign in instead of retrying forever`() =
        runTest {
            respond(403)
            respond(403)
            val credentials = FakeCredentials(server.hostName, "old", "new")
            failsWith<ApiException.NotSignedIn> { api(credentials).list() }
            assertEquals(2, server.requestCount)
        }

    @Test
    fun `a redirect to the Access login page means the login has expired`() = runTest {
        respond(
            302,
            "",
            "Location" to
                "https://family.cloudflareaccess.com/cdn-cgi/access/login/nestodo.example.com",
        )
        val credentials = FakeCredentials(server.hostName, "old", null)
        failsWith<ApiException.NotSignedIn> { api(credentials).list() }
    }

    @Test
    fun `a todo deleted on another device is reported as not found so the app can drop it`() =
        runTest {
            respond(404, """{"error":"not_found","message":"Todo not found"}""")
            assertEquals(
                3L,
                failsWith<ApiException.NotFound> { api().delete(3, recursive = false) }.id,
            )
        }

    @Test
    fun `a change the server rejects is reported as invalid input`() = runTest {
        respond(400, """{"error":"invalid_placement"}""")
        failsWith<ApiException.Invalid> { api().move(3, parentId = 3, index = 0) }
    }

    @Test
    fun `the app keeps working when the server adds fields to a todo`() = runTest {
        respond(
            200,
            """{"todos":[{"id":1,"parentId":null,"position":0,"title":"a","completedAt":null,"collapsed":false,"createdAt":"x"}]}""",
        )
        assertEquals("a", api().list().single().title)
    }

    @Test
    fun `the webhook is read with its secrets hidden and whether the server can send webhooks`() =
        runTest {
            respond(
                200,
                """{"available":true,"webhook":{"hasToken":true,"unreadable":false,"url":null,
                    "headers":[{"name":"X-Api-Key","value":"","secret":true}],
                    "project":"Side projects","lastSentAt":"2026-11-11 09:00:00","lastError":null}}""",
            )
            assertEquals(
                Webhooks(
                    available = true,
                    webhook =
                        Webhook(
                            url = null,
                            hasToken = true,
                            headers = listOf(WebhookHeader("X-Api-Key", "", secret = true)),
                            project = "Side projects",
                            lastSentAt = "2026-11-11 09:00:00",
                        ),
                ),
                api().webhooks(),
            )
            assertEquals("/api/v1/webhook", server.takeRequest().url.encodedPath)
        }

    @Test
    fun `removing the saved token sends an explicit null, because a blank token keeps the saved one`() =
        runTest {
            respond(200, """{"available":true,"webhook":{"hasToken":false,"project":"Work"}}""")
            api()
                .saveWebhook(
                    WebhookEdit(
                        url = "",
                        urlSecret = true,
                        token = null,
                        headers = listOf(WebhookHeader("X-Api-Key", "", secret = true)),
                        project = "Work",
                    )
                )
            val request = server.takeRequest()
            assertEquals("PUT", request.method)
            assertEquals("/api/v1/webhook", request.url.encodedPath)
            val body = request.json()
            assertEquals(JsonNull, body["token"])
            assertEquals(JsonPrimitive(""), body["url"])
            assertEquals(
                Json.parseToJsonElement("""[{"name":"X-Api-Key","value":"","secret":true}]"""),
                body["headers"],
            )
        }

    @Test
    fun `a refused webhook value names its field, so the form can show the message under it`() =
        runTest {
            respond(
                400,
                """{"error":"Validation failed","issues":[{"slot":"body","issues":[
                    {"message":"Enter an http or https URL","path":"url"},
                    {"message":"A header name is required","path":"headers.0.name"}
                ]}]}""",
            )
            val refused =
                failsWith<ApiException.Invalid> {
                    api().saveWebhook(WebhookEdit("ftp://x", true, "", emptyList(), "Work"))
                }
            assertEquals(
                mapOf(
                    "url" to "Enter an http or https URL",
                    "headers" to "A header name is required",
                ),
                refused.fields,
            )
        }

    @Test
    fun `removing the webhook asks the server to delete it`() = runTest {
        respond(204)
        api().removeWebhook()
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/webhook", request.url.encodedPath)
    }

    @Test
    fun `usage data counts as unavailable on a server that does not say, so an older server shows no switch`() =
        runTest {
            respond(200, """{"enabled":true}""")
            assertEquals(Analytics(available = false, enabled = true), api().analytics())
        }

    @Test
    fun `the PostHog project token the server sends is kept, so usage data goes to the project this server chose`() =
        runTest {
            respond(200, """{"available":true,"enabled":true,"token":"phc_test"}""")
            assertEquals(
                Analytics(available = true, enabled = true, token = "phc_test"),
                api().analytics(),
            )
        }

    @Test
    fun `turning usage data on sends the choice and returns what the server saved`() = runTest {
        respond(200, """{"enabled":true}""")
        assertEquals(true, api().setAnalytics(true))
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/analytics", request.url.encodedPath)
        assertEquals(JsonPrimitive(true), request.json()["enabled"])
    }

    @Test
    fun `a profile with no name or picture reads them as null, so the app shows an empty Name field and the generic icon`() =
        runTest {
            respond(200, """{"email":"kim@example.com","name":null,"avatarUrl":null}""")
            assertEquals(Profile("kim@example.com"), api().profile())
            assertEquals("/api/v1/profile", server.takeRequest().url.encodedPath)
        }

    @Test
    fun `a name is sent as typed and the saved one is read back, because the server trims it and keeps a blank one as no name`() =
        runTest {
            respond(200, """{"email":"kim@example.com","name":"Kim","avatarUrl":null}""")
            assertEquals("Kim", api().saveName("  Kim  ").name)
            val request = server.takeRequest()
            assertEquals("PUT", request.method)
            assertEquals("/api/v1/profile", request.url.encodedPath)
            assertEquals(JsonPrimitive("  Kim  "), request.json()["name"])
        }

    @Test
    fun `a refused name names its field, so the form can show the message under it`() = runTest {
        respond(
            400,
            """{"error":"Validation failed","issues":[{"slot":"body","issues":[
                {"message":"The name must be 50 characters or fewer","path":"name"}
            ]}]}""",
        )
        val refused = failsWith<ApiException.Invalid> { api().saveName("x".repeat(51)) }
        assertEquals(mapOf("name" to "The name must be 50 characters or fewer"), refused.fields)
    }

    @Test
    fun `a picture is sent as standard base64 inside JSON, because the server accepts only JSON bodies`() =
        runTest {
            val image = byteArrayOf(0x52, 0x49, 0x46, 0x46, -5, -1, 0x00, 0x3e)
            respond(
                200,
                """{"email":"kim@example.com","name":null,"avatarUrl":"/api/v1/avatars/abc"}""",
            )
            assertEquals("/api/v1/avatars/abc", api().saveAvatar(image).avatarUrl)
            val request = server.takeRequest()
            assertEquals("PUT", request.method)
            assertEquals("/api/v1/profile/avatar", request.url.encodedPath)
            val sent = (request.json()["image"] as JsonPrimitive).content
            assertEquals(Base64.getEncoder().encodeToString(image), sent)
            assertArrayEquals(image, Base64.getDecoder().decode(sent))
        }

    @Test
    fun `a picture the server refuses names the image field, so the message shows next to the picture`() =
        runTest {
            respond(
                400,
                """{"error":"Validation failed","issues":[{"slot":"body","issues":[
                    {"message":"The image must be a PNG, JPEG or WebP file","path":"image"}
                ]}]}""",
            )
            val refused = failsWith<ApiException.Invalid> { api().saveAvatar(byteArrayOf(1)) }
            assertEquals(
                mapOf("image" to "The image must be a PNG, JPEG or WebP file"),
                refused.fields,
            )
        }

    @Test
    fun `removing the picture asks the server to delete it`() = runTest {
        respond(204)
        api().removeAvatar()
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/profile/avatar", request.url.encodedPath)
    }

    @Test
    fun `the picture is downloaded byte for byte with the Access token, because the server shows it only to its owner`() =
        runTest {
            val image = byteArrayOf(-119, 0x50, 0x4e, 0x47, 0x00, -1, 0x0a)
            server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(image)).build())
            val credentials = FakeCredentials(server.hostName, "app-token", null)
            assertArrayEquals(image, api(credentials).avatar("/api/v1/avatars/abc"))
            val request = server.takeRequest()
            assertEquals("/api/v1/avatars/abc", request.url.encodedPath)
            assertEquals("app-token", request.headers["cf-access-token"])
        }

    @Test
    fun `a picture on another port is not downloaded, because the Access token would go along to whoever listens there`() =
        runTest {
            MockWebServer().use { other ->
                other.enqueue(
                    MockResponse.Builder().code(200).body(Buffer().write(byteArrayOf(1))).build()
                )
                other.start()
                val credentials = FakeCredentials(server.hostName, "app-token", null)
                failsWith<IllegalArgumentException> {
                    api(credentials).avatar(other.url("/api/v1/avatars/abc").toString())
                }
                assertEquals(0, other.requestCount)
            }
        }

    @Test
    fun `a picture address outside the avatars is not requested, so a profile cannot send the token to another endpoint`() =
        runTest {
            respond(200, """{"todos":[]}""")
            val credentials = FakeCredentials(server.hostName, "app-token", null)
            failsWith<IllegalArgumentException> {
                api(credentials).avatar("/api/v1/avatars/../todos")
            }
            assertEquals(0, server.requestCount)
        }

    private val iconJson =
        """{"id":"3f2a9c1e-0000-4000-8000-000000000001","name":"ミケ","url":"/api/v1/icons/3f2a9c1e-0000-4000-8000-000000000001/image"}"""

    @Test
    fun `the member's images are read in the order the server keeps, so My icons shows them oldest first`() =
        runTest {
            respond(
                200,
                """{"icons":[$iconJson,{"id":"b","name":"Crest","url":"/api/v1/icons/b/image"}]}""",
            )
            val icons = api().icons()
            assertEquals(listOf("ミケ", "Crest"), icons.map { it.name })
            assertEquals("image:3f2a9c1e-0000-4000-8000-000000000001", icons.first().value)
            assertEquals("/api/v1/icons", server.takeRequest().url.encodedPath)
        }

    @Test
    fun `a new image is sent with its name as standard base64 inside JSON, because the server accepts only JSON bodies`() =
        runTest {
            val image = byteArrayOf(0x52, 0x49, 0x46, 0x46, -5, -1, 0x00, 0x3e)
            respond(201, """{"icon":$iconJson}""")
            assertEquals("ミケ", api().addIcon("ミケ", image).name)
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/icons", request.url.encodedPath)
            assertEquals(
                Json.parseToJsonElement(
                    """{"name":"ミケ","image":"${Base64.getEncoder().encodeToString(image)}"}"""
                ),
                request.json(),
            )
        }

    @Test
    fun `renaming and deleting an image address it by its id and send only the name, so nothing else about it changes`() =
        runTest {
            respond(200, """{"icon":$iconJson}""")
            respond(204)
            api().renameIcon("3f2a9c1e-0000-4000-8000-000000000001", "Tama")
            api().deleteIcon("3f2a9c1e-0000-4000-8000-000000000001")
            val renamed = server.takeRequest()
            val deleted = server.takeRequest()
            assertEquals("PATCH", renamed.method)
            assertEquals(
                "/api/v1/icons/3f2a9c1e-0000-4000-8000-000000000001",
                renamed.url.encodedPath,
            )
            assertEquals(Json.parseToJsonElement("""{"name":"Tama"}"""), renamed.json())
            assertEquals("DELETE", deleted.method)
            assertEquals(
                "/api/v1/icons/3f2a9c1e-0000-4000-8000-000000000001",
                deleted.url.encodedPath,
            )
        }

    @Test
    fun `an image id is sent as one path segment, so an odd id can never reach another endpoint with the token`() =
        runTest {
            respond(204)
            api().deleteIcon("../todos/3")
            assertEquals("/api/v1/icons/..%2Ftodos%2F3", server.takeRequest().url.encodedPath)
        }

    @Test
    fun `a refusal keeps the server's message, so the member reads why an image was not added`() =
        runTest {
            respond(409, """{"error":"too_many_icons","message":"You can add up to 50 images"}""")
            respond(404, """{"error":"not_found","message":"Icon not found"}""")
            val full = failsWith<ApiException.Server> { api().addIcon("Tama", byteArrayOf(1)) }
            val gone = failsWith<ApiException.Server> { api().renameIcon("gone", "Tama") }
            assertEquals(409, full.status)
            assertEquals("You can add up to 50 images", full.serverMessage)
            assertEquals(404, gone.status)
            assertEquals("Icon not found", gone.serverMessage)
        }

    @Test
    fun `a refused todo icon keeps the server's message along with any field messages`() = runTest {
        respond(400, """{"error":"invalid_icon","message":"Icon not found"}""")
        val refused = failsWith<ApiException.Invalid> { api().setIcon(3, "image:gone") }
        assertEquals("Icon not found", refused.serverMessage)
    }

    @Test
    fun `an image is downloaded byte for byte with the Access token, because the server shows it only to its owner`() =
        runTest {
            val image = byteArrayOf(0x52, 0x49, 0x46, 0x46, 0x00, -1, 0x0a)
            server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(image)).build())
            val credentials = FakeCredentials(server.hostName, "app-token", null)
            assertArrayEquals(image, api(credentials).iconImage("/api/v1/icons/abc/image"))
            val request = server.takeRequest()
            assertEquals("/api/v1/icons/abc/image", request.url.encodedPath)
            assertEquals("app-token", request.headers["cf-access-token"])
        }

    @Test
    fun `an image address outside the icons is not requested, so an icon list cannot send the token to another endpoint`() =
        runTest {
            val credentials = FakeCredentials(server.hostName, "app-token", null)
            failsWith<IllegalArgumentException> {
                api(credentials).iconImage("/api/v1/icons/../todos")
            }
            failsWith<IllegalArgumentException> {
                api(credentials).iconImage("https://elsewhere.example.com/api/v1/icons/a/image")
            }
            assertEquals(0, server.requestCount)
        }
}
