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
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// The whole stack against a real PostgreSQL migrated by Flyway from version zero ([STY-85]).
@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["SPRING_DATASOURCE_PASSWORD=test"]
)
class EventListApiTests {

    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:18")
    }

    @Value("\${local.server.port}")
    private var port: Int = 0

    @Autowired
    private lateinit var jdbc: JdbcClient

    private val client = HttpClient.newHttpClient()
    private val json = JsonMapper.builder().build()

    @BeforeEach
    fun seed() {
        jdbc.sql("TRUNCATE events, venues RESTART IDENTITY CASCADE").update()
        jdbc.sql(
            """
            INSERT INTO venues (id, name, city, country, time_zone) VALUES
              (1, 'Teatro Regio', 'Torino', 'IT', 'Europe/Rome'),
              (2, 'Madison Square Garden', 'New York', 'US', 'America/New_York')
            """
        ).update()
        // Event 3 starts at the same instant as event 1: the tie is broken by id.
        jdbc.sql(
            """
            INSERT INTO events (id, title, genre, starts_at, sales_open_at, venue_id) VALUES
              (1, 'La Traviata', 'Opera', '2029-09-01T19:00:00Z', '2029-06-01T08:00:00Z', 1),
              (2, 'Tosca',       'Opera', '2029-12-15T19:30:00Z', '2029-06-15T08:00:00Z', 1),
              (3, 'Rock Night',  'Rock',  '2029-09-01T19:00:00Z', '2029-07-01T14:00:00Z', 2),
              (4, 'Aida',        'Opera', '2029-10-10T18:00:00Z', '2029-07-10T08:00:00Z', 1)
            """
        ).update()
    }

    private fun get(path: String, headers: Map<String, String> = emptyMap()): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI("http://localhost:$port$path")).GET()
        headers.forEach { (name, value) -> builder.header(name, value) }
        return client.send(builder.build(), BodyHandlers.ofString())
    }

    private fun page(path: String): JsonNode {
        val r = get(path)
        assertEquals(200, r.statusCode(), r.body())
        return json.readTree(r.body())
    }

    private fun JsonNode.ids(): List<Long> = this["items"].iterator().asSequence().map { it["id"].asLong() }.toList()

    @Test
    fun `pages follow startsAt then id, and the last page has no cursor`() {
        val first = page("/api/v1/events?limit=2")
        assertEquals(listOf(1L, 3L), first.ids())
        assertEquals(2, first["limit"].asInt())
        val cursor = first["nextCursor"].asString()

        val second = page("/api/v1/events?limit=2&cursor=$cursor")
        assertEquals(listOf(4L, 2L), second.ids())
        assertTrue(second["nextCursor"].isNull)
    }

    @Test
    fun `descending and title sorts page with ascending id as tie-breaker`() {
        val first = page("/api/v1/events?limit=3&sort=-startsAt")
        assertEquals(listOf(2L, 4L, 1L), first.ids())
        assertEquals(listOf(3L), page("/api/v1/events?limit=3&sort=-startsAt&cursor=${first["nextCursor"].asString()}").ids())

        val byTitle = page("/api/v1/events?limit=2&sort=title")
        assertEquals(listOf(4L, 1L), byTitle.ids())
        assertEquals(listOf(3L, 2L), page("/api/v1/events?limit=2&sort=title&cursor=${byTitle["nextCursor"].asString()}").ids())
    }

    @Test
    fun `startsAt carries the venue's offset at that date, salesOpenAt an explicit offset`() {
        val items = page("/api/v1/events")["items"]
        val traviata = items[0]
        assertEquals("2029-09-01T21:00:00+02:00", traviata["startsAt"].asString())
        assertEquals("2029-06-01T10:00:00+02:00", traviata["salesOpenAt"].asString())
        assertEquals("Europe/Rome", traviata["venue"]["timeZone"].asString())
        assertEquals("IT", traviata["venue"]["country"].asString())
        assertEquals("2029-09-01T15:00:00-04:00", items[1]["startsAt"].asString())
        assertEquals("2029-12-15T20:30:00+01:00", items[3]["startsAt"].asString())
    }

    @Test
    fun `filters combine with AND and compare instants`() {
        // fromDate inclusive, toDate exclusive; `+` percent-encoded as the contract requires.
        assertEquals(listOf(4L), page("/api/v1/events?fromDate=2029-09-01T21:00:01%2B02:00&toDate=2029-12-15T19:30:00Z").ids())
        assertEquals(listOf(1L, 3L), page("/api/v1/events?toDate=2029-09-01T19:00:01Z").ids())
        assertEquals(listOf(2L), page("/api/v1/events?title=TOS").ids())
        assertEquals(emptyList(), page("/api/v1/events?title=%25").ids())
        assertEquals(listOf(3L), page("/api/v1/events?country=US").ids())
        assertEquals(listOf(1L, 4L), page("/api/v1/events?city=torino&genre=opera&toDate=2029-11-01T00:00:00Z").ids())
        assertEquals(listOf(3L), page("/api/v1/events?venueId=2").ids())
    }

    @Test
    fun `the limit is clamped to the configured maximum`() {
        assertEquals(200, page("/api/v1/events?limit=500")["limit"].asInt())
        assertEquals(50, page("/api/v1/events")["limit"].asInt())
    }

    @Test
    fun `the list is publicly cacheable and readable from the web page origin`() {
        val r = get("/api/v1/events", mapOf("Origin" to "http://localhost:5173"))
        assertEquals(200, r.statusCode())
        assertEquals("public, max-age=300", r.headers().firstValue("Cache-Control").orElse(null))
        assertEquals("http://localhost:5173", r.headers().firstValue("Access-Control-Allow-Origin").orElse(null))
        assertTrue(r.headers().firstValue("Access-Control-Expose-Headers").orElse("").contains("X-Request-Id"))
        assertEquals(403, get("/api/v1/events", mapOf("Origin" to "http://evil.example")).statusCode())
    }

    @Test
    fun `unparseable parameters are a 400 MALFORMED_REQUEST`() {
        val cursor = page("/api/v1/events?limit=1&title=a")["nextCursor"].asString()
        listOf(
            "fromDate=2029-09-01T00:00:00",
            "fromDate=2029-10-01T00:00:00Z&toDate=2029-09-01T00:00:00Z",
            "sort=price",
            "limit=0",
            "limit=ten",
            "country=Italy",
            "cursor=not-a-cursor",
            "title=b&cursor=$cursor",
            "title=a&sort=-startsAt&cursor=$cursor"
        ).forEach { query ->
            val r = get("/api/v1/events?$query")
            assertEquals(400, r.statusCode(), query)
            assertTrue(r.headers().firstValue("Content-Type").get().startsWith("application/problem+json"), query)
            assertEquals("MALFORMED_REQUEST", json.readTree(r.body())["code"].asString(), query)
        }
    }
}
