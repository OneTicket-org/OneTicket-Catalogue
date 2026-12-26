package org.oneticket.catalogue.events

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.jdbc.core.simple.JdbcClient
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpResponse.BodyHandlers
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `replaceEvent`, `updateEvent` and `deleteEvent` against a real PostgreSQL ([STY-85]). */
@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["SPRING_DATASOURCE_PASSWORD=test"]
)
class EventWriteApiTests {

    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:18")

        private const val JSON = "application/json"
        private const val MERGE_PATCH = "application/merge-patch+json"
        private val REPLACEMENT = """
            {"title":"Tosca","genre":"Drama","startsAt":"2029-10-01T19:00:00Z",
             "salesOpenAt":"2029-07-01T08:00:00Z","venueId":2}
        """.trimIndent()
    }

    @Value("\${local.server.port}")
    private var port: Int = 0

    @Autowired
    private lateinit var jdbc: JdbcClient

    private val client = HttpClient.newHttpClient()
    private val json = JsonMapper.builder().build()

    // Event 1 is still editable; the sales of event 2 are already open.
    @BeforeEach
    fun seed() {
        jdbc.sql("TRUNCATE events, venues, idempotency_keys RESTART IDENTITY CASCADE").update()
        jdbc.sql(
            """
            INSERT INTO venues (id, name, city, country, time_zone) VALUES
              (1, 'Teatro Regio', 'Torino', 'IT', 'Europe/Rome'),
              (2, 'Madison Square Garden', 'New York', 'US', 'America/New_York')
            """
        ).update()
        jdbc.sql(
            """
            INSERT INTO events (id, title, genre, starts_at, sales_open_at, venue_id) VALUES
              (1, 'La Traviata', 'Opera', '2029-09-01T19:00:00Z', '2029-06-01T08:00:00Z', 1),
              (2, 'Aida',        'Opera', '2029-09-01T19:00:00Z', '2020-01-01T08:00:00Z', 1)
            """
        ).update()
    }

    private fun send(
        method: String,
        path: String,
        body: String? = null,
        contentType: String = JSON,
        headers: Map<String, String> = emptyMap()
    ): HttpResponse<String> {
        val publisher = body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody()
        val builder = HttpRequest.newBuilder(URI("http://localhost:$port$path")).method(method, publisher)
        if (body != null) builder.header("Content-Type", contentType)
        headers.forEach { (name, value) -> builder.header(name, value) }
        return client.send(builder.build(), BodyHandlers.ofString())
    }

    private fun patch(body: String, id: Long = 1, headers: Map<String, String> = emptyMap()) =
        send("PATCH", "/api/v1/events/$id", body, MERGE_PATCH, headers)

    private fun body(response: HttpResponse<String>): JsonNode = json.readTree(response.body())

    private fun assertProblem(status: Int, code: String, response: HttpResponse<String>) {
        assertEquals(status, response.statusCode(), response.body())
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/problem+json"))
        assertEquals(code, body(response)["code"].asString(), response.body())
    }

    @Test
    fun `PUT replaces every field and returns the new ETag`() {
        val response = send("PUT", "/api/v1/events/1", REPLACEMENT, headers = mapOf("If-Match" to "\"v0-0\""))

        assertEquals(200, response.statusCode(), response.body())
        assertEquals("\"v1-0\"", response.headers().firstValue("ETag").orElse(null))
        assertEquals("Tosca", body(response)["title"].asString())
        assertEquals(2L, body(response)["venue"]["id"].asLong())
        assertEquals("2029-10-01T15:00:00-04:00", body(response)["startsAt"].asString())
        assertEquals(body(response), body(send("GET", "/api/v1/events/1")))
    }

    @Test
    fun `PATCH keeps the absent fields`() {
        val response = patch("""{"title":"Rigoletto"}""")

        assertEquals(200, response.statusCode(), response.body())
        assertEquals("\"v1-0\"", response.headers().firstValue("ETag").orElse(null))
        assertEquals("Rigoletto", body(response)["title"].asString())
        assertEquals("Opera", body(response)["genre"].asString())
        assertEquals("2029-09-01T21:00:00+02:00", body(response)["startsAt"].asString())
        assertEquals(1L, body(response)["venue"]["id"].asLong())
    }

    @Test
    fun `PATCH rejects null, blank, empty and inconsistent changes`() {
        listOf(
            """{"title":null}""" to "title",
            """{"venueId":null}""" to "venueId",
            """{"genre":" "}""" to "genre",
            """{"venueId":0}""" to "venueId",
            """{"salesOpenAt":"2029-09-02T00:00:00Z"}""" to "salesOpenAt",
            "{}" to "body"
        ).forEach { (patch, field) ->
            val response = patch(patch)
            assertProblem(422, "VALIDATION_FAILED", response)
            assertEquals(field, body(response)["errors"][0]["field"].asString(), patch)
        }
    }

    @Test
    fun `PATCH is strict about the body and its media type`() {
        assertProblem(400, "MALFORMED_REQUEST", patch("""{"owner":"me"}"""))
        assertProblem(400, "MALFORMED_REQUEST", patch("""{"venueId":"1"}"""))
        assertProblem(400, "MALFORMED_REQUEST", patch("""{"startsAt":"2029-09-01T19:00:00"}"""))
        assertProblem(415, "UNSUPPORTED_MEDIA_TYPE", send("PATCH", "/api/v1/events/1", """{"title":"X"}"""))
    }

    @Test
    fun `a venue that does not exist is a 422 and changes nothing`() {
        assertProblem(422, "VENUE_NOT_FOUND", patch("""{"title":"X","venueId":999}"""))
        assertEquals("La Traviata", body(send("GET", "/api/v1/events/1"))["title"].asString())
    }

    @Test
    fun `DELETE removes the event and a repetition is a 404`() {
        assertEquals(204, send("DELETE", "/api/v1/events/1").statusCode())
        assertProblem(404, "EVENT_NOT_FOUND", send("DELETE", "/api/v1/events/1"))
        assertProblem(404, "EVENT_NOT_FOUND", send("PUT", "/api/v1/events/1", REPLACEMENT))
        assertProblem(404, "EVENT_NOT_FOUND", patch("""{"title":"X"}"""))
    }

    @Test
    fun `nothing changes once sales are open`() {
        assertProblem(409, "SALES_OPEN", send("PUT", "/api/v1/events/2", REPLACEMENT))
        assertProblem(409, "SALES_OPEN", patch("""{"title":"X"}""", id = 2))
        assertProblem(409, "SALES_OPEN", send("DELETE", "/api/v1/events/2"))
        assertEquals("Aida", body(send("GET", "/api/v1/events/2"))["title"].asString())
    }

    @Test
    fun `a stale If-Match is a 412`() {
        val stale = mapOf("If-Match" to "\"v7-0\"")
        assertProblem(412, "EVENT_VERSION_MISMATCH", send("PUT", "/api/v1/events/1", REPLACEMENT, headers = stale))
        assertProblem(412, "EVENT_VERSION_MISMATCH", patch("""{"title":"X"}""", headers = stale))
        assertProblem(412, "EVENT_VERSION_MISMATCH", send("DELETE", "/api/v1/events/1", headers = stale))
    }

    // Check-then-act needs a concurrency test ([STY-84]).
    @Test
    fun `of many concurrent writes with the same ETag only one succeeds`() {
        val executor = Executors.newFixedThreadPool(6)
        val start = CountDownLatch(1)
        try {
            val calls = (1..6).map { n ->
                executor.submit<HttpResponse<String>> {
                    start.await()
                    patch("""{"title":"Writer $n"}""", headers = mapOf("If-Match" to "\"v0-0\""))
                }
            }
            start.countDown()
            val statuses = calls.map { it.get(30, TimeUnit.SECONDS).statusCode() }
            assertEquals(1, statuses.count { it == 200 }, statuses.toString())
            assertEquals(5, statuses.count { it == 412 }, statuses.toString())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `the web page origin may preflight the write methods`() {
        listOf("PUT", "PATCH", "DELETE").forEach { method ->
            val response = send(
                "OPTIONS", "/api/v1/events/1",
                headers = mapOf("Origin" to "http://localhost:5173", "Access-Control-Request-Method" to method)
            )
            assertEquals(200, response.statusCode(), method)
        }
    }
}
