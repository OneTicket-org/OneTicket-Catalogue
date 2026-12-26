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
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["SPRING_DATASOURCE_PASSWORD=test"]
)
class EventAndVenueCreateApiTests {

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
        jdbc.sql("TRUNCATE events, venues, idempotency_keys RESTART IDENTITY CASCADE").update()
        jdbc.sql(
            """
            INSERT INTO venues (name, city, country, time_zone) VALUES
              ('Teatro Regio', 'Torino', 'IT', 'Europe/Rome')
            """
        ).update()
    }

    private fun post(path: String, idempotencyKey: String?, bodyJson: String): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI("http://localhost:$port$path"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(bodyJson))
        if (idempotencyKey != null) {
            builder.header("Idempotency-Key", idempotencyKey)
        }
        return client.send(builder.build(), BodyHandlers.ofString())
    }

    @Test
    fun `createVenue creates a venue and returns 201 with Location and ETag`() {
        val key = UUID.randomUUID().toString()
        val payload = """
            {
                "name": "Teatro alla Scala",
                "city": "Milano",
                "country": "IT",
                "timeZone": "Europe/Rome"
            }
        """.trimIndent()

        val response = post("/api/v1/venues", key, payload)

        assertEquals(201, response.statusCode(), response.body())
        assertTrue(response.headers().firstValue("Location").orElse("").startsWith("/api/v1/venues/"))
        assertEquals("\"v0\"", response.headers().firstValue("ETag").orElse(null))

        val body: JsonNode = json.readTree(response.body())
        assertTrue(body["id"].asLong() > 0)
        assertEquals("Teatro alla Scala", body["name"].asText())
        assertEquals("Milano", body["city"].asText())
        assertEquals("IT", body["country"].asText())
        assertEquals("Europe/Rome", body["timeZone"].asText())
    }

    @Test
    fun `createVenue is idempotent when key is reused with identical payload`() {
        val key = UUID.randomUUID().toString()
        val payload = """
            {
                "name": "Arena di Verona",
                "city": "Verona",
                "country": "IT",
                "timeZone": "Europe/Rome"
            }
        """.trimIndent()

        val first = post("/api/v1/venues", key, payload)
        assertEquals(201, first.statusCode(), first.body())

        val second = post("/api/v1/venues", key, payload)
        assertEquals(201, second.statusCode(), second.body())
        assertEquals(first.body(), second.body())
    }

    @Test
    fun `createVenue rejects key reuse with different payload with 422 IDEMPOTENCY_KEY_REUSED`() {
        val key = UUID.randomUUID().toString()
        val payload1 = """
            {
                "name": "Teatro San Carlo",
                "city": "Napoli",
                "country": "IT",
                "timeZone": "Europe/Rome"
            }
        """.trimIndent()

        val payload2 = """
            {
                "name": "Teatro San Carlo Updated",
                "city": "Napoli",
                "country": "IT",
                "timeZone": "Europe/Rome"
            }
        """.trimIndent()

        val first = post("/api/v1/venues", key, payload1)
        assertEquals(201, first.statusCode())

        val second = post("/api/v1/venues", key, payload2)
        assertEquals(422, second.statusCode())

        val body = json.readTree(second.body())
        assertEquals("IDEMPOTENCY_KEY_REUSED", body["code"].asText())
    }

    @Test
    fun `createVenue rejects non-UUID key with 400 MALFORMED_REQUEST`() {
        val payload = """
            {
                "name": "Teatro Massimo",
                "city": "Palermo",
                "country": "IT",
                "timeZone": "Europe/Rome"
            }
        """.trimIndent()

        val response = post("/api/v1/venues", "not-a-valid-uuid", payload)

        assertEquals(400, response.statusCode())
        val body = json.readTree(response.body())
        assertEquals("MALFORMED_REQUEST", body["code"].asText())
    }

    @Test
    fun `createVenue rejects invalid country pattern with 422 VALIDATION_FAILED`() {
        val key = UUID.randomUUID().toString()
        val payload = """
            {
                "name": "Royal Opera",
                "city": "London",
                "country": "GBR",
                "timeZone": "Europe/London"
            }
        """.trimIndent()

        val response = post("/api/v1/venues", key, payload)

        assertEquals(422, response.statusCode())
        val body = json.readTree(response.body())
        assertEquals("VALIDATION_FAILED", body["code"].asText())
        val errors = body["errors"]
        assertNotNull(errors)
        assertEquals("country", errors[0]["field"].asText())
        assertEquals("INVALID_FORMAT", errors[0]["code"].asText())
        assertEquals("Must be an ISO 3166-1 alpha-2 code.", errors[0]["detail"].asText())
    }

    @Test
    fun `createVenue rejects invalid timeZone with 400 MALFORMED_REQUEST`() {
        val key = UUID.randomUUID().toString()
        val payload = """
            {
                "name": "Invalid Zone Venue",
                "city": "Unknown",
                "country": "IT",
                "timeZone": "Invalid/Time_Zone_Name"
            }
        """.trimIndent()

        val response = post("/api/v1/venues", key, payload)

        assertEquals(400, response.statusCode())
        val body = json.readTree(response.body())
        assertEquals("MALFORMED_REQUEST", body["code"].asText())
    }

    @Test
    fun `createEvent creates an event at an existing venue and returns 201 with Location and ETag`() {
        val key = UUID.randomUUID().toString()
        val payload = """
            {
                "title": "Don Giovanni",
                "genre": "Opera",
                "startsAt": "2029-10-15T19:00:00+02:00",
                "salesOpenAt": "2029-06-01T08:00:00Z",
                "venueId": 1
            }
        """.trimIndent()

        val response = post("/api/v1/events", key, payload)

        assertEquals(201, response.statusCode(), response.body())
        assertTrue(response.headers().firstValue("Location").orElse("").startsWith("/api/v1/events/"))
        assertEquals("\"v0-0\"", response.headers().firstValue("ETag").orElse(null))

        val body = json.readTree(response.body())
        assertTrue(body["id"].asLong() > 0)
        assertEquals("Don Giovanni", body["title"].asText())
        assertEquals("Opera", body["genre"].asText())
        assertEquals(1L, body["venue"]["id"].asLong())
        assertEquals("Teatro Regio", body["venue"]["name"].asText())
    }

    @Test
    fun `createEvent rejects non-existent venueId with 422 VENUE_NOT_FOUND`() {
        val key = UUID.randomUUID().toString()
        val payload = """
            {
                "title": "Unballo in maschera",
                "genre": "Opera",
                "startsAt": "2029-10-15T19:00:00Z",
                "salesOpenAt": "2029-06-01T08:00:00Z",
                "venueId": 999
            }
        """.trimIndent()

        val response = post("/api/v1/events", key, payload)

        assertEquals(422, response.statusCode(), response.body())
        val body = json.readTree(response.body())
        assertEquals("VENUE_NOT_FOUND", body["code"].asText())
    }

    @Test
    fun `createEvent rejects salesOpenAt after startsAt with 422 VALIDATION_FAILED`() {
        val key = UUID.randomUUID().toString()
        val payload = """
            {
                "title": "Nabucco",
                "genre": "Opera",
                "startsAt": "2029-09-01T19:00:00Z",
                "salesOpenAt": "2029-09-02T08:00:00Z",
                "venueId": 1
            }
        """.trimIndent()

        val response = post("/api/v1/events", key, payload)

        assertEquals(422, response.statusCode(), response.body())
        val body = json.readTree(response.body())
        assertEquals("VALIDATION_FAILED", body["code"].asText())
        val errors = body["errors"]
        assertNotNull(errors)
        assertEquals("salesOpenAt", errors[0]["field"].asText())
        assertEquals("OUT_OF_RANGE", errors[0]["code"].asText())
    }

    @Test
    fun `venue location can be read and conditionally revalidated`() {
        val payload = """{"name":"Arena","city":"Milano","country":"IT","timeZone":"Europe/Rome"}"""
        val created = post("/api/v1/venues", UUID.randomUUID().toString(), payload)
        assertEquals(201, created.statusCode(), created.body())
        val location = created.headers().firstValue("Location").orElseThrow()
        val etag = created.headers().firstValue("ETag").orElseThrow()
        val request = HttpRequest.newBuilder(URI("http://localhost:$port$location")).GET()
        val read = client.send(request.build(), BodyHandlers.ofString())
        assertEquals(200, read.statusCode())
        assertEquals(json.readTree(created.body()), json.readTree(read.body()))
        val conditional = client.send(request.header("If-None-Match", etag).build(), BodyHandlers.ofString())
        assertEquals(304, conditional.statusCode())
        assertEquals("", conditional.body())
    }

    @Test
    fun `venue list filters and paginates without repeating rows`() {
        jdbc.sql("INSERT INTO venues (name, city, country, time_zone) VALUES ('Arena', 'Torino', 'IT', 'Europe/Rome'), ('Arena', 'Torino', 'IT', 'Europe/Rome'), ('Other', 'Milano', 'IT', 'Europe/Rome')").update()
        fun get(path: String) = client.send(HttpRequest.newBuilder(URI("http://localhost:$port$path")).GET().build(), BodyHandlers.ofString())
        val first = get("/api/v1/venues?city=Torino&limit=2")
        assertEquals(200, first.statusCode(), first.body())
        val page = json.readTree(first.body())
        assertEquals(2, page["items"].size())
        val cursor = page["nextCursor"].asText()
        val second = get("/api/v1/venues?city=Torino&limit=2&cursor=$cursor")
        assertEquals(200, second.statusCode(), second.body())
        val last = json.readTree(second.body())
        assertEquals(1, last["items"].size())
        assertTrue(last["nextCursor"].isNull)
        assertEquals(400, get("/api/v1/venues?city=Milano&cursor=$cursor").statusCode())
    }

    @Test
    fun `invalid country zone and equal event times are rejected`() {
        val key = UUID.randomUUID().toString()
        val invalidCountry = post("/api/v1/venues", key, """{"name":"Arena","city":"Milano","country":"ZZ","timeZone":"Europe/Rome"}""")
        assertEquals(422, invalidCountry.statusCode(), invalidCountry.body())
        val invalidZone = post("/api/v1/venues", UUID.randomUUID().toString(), """{"name":"Arena","city":"Milano","country":"IT","timeZone":"+02:00"}""")
        assertEquals(400, invalidZone.statusCode(), invalidZone.body())
        val event = post("/api/v1/events", UUID.randomUUID().toString(), """{"title":"Event","genre":"Opera","startsAt":"2029-09-01T19:00:00Z","salesOpenAt":"2029-09-01T19:00:00Z","venueId":1}""")
        assertEquals(422, event.statusCode(), event.body())
    }

    @Test
    fun `concurrent retries create one venue and replay the response`() {
        val key = UUID.randomUUID().toString()
        val payload = """{"name":"Arena","city":"Milano","country":"IT","timeZone":"Europe/Rome"}"""
        val executor = Executors.newFixedThreadPool(6)
        val start = CountDownLatch(1)
        try {
            val calls = (1..6).map { executor.submit<HttpResponse<String>> { start.await(); post("/api/v1/venues", key, payload) } }
            start.countDown()
            val responses = calls.map { it.get(30, TimeUnit.SECONDS) }
            responses.forEach { assertEquals(201, it.statusCode(), it.body()) }
            assertEquals(1, responses.map { it.body() }.distinct().size)
            assertEquals(1, responses.map { it.headers().firstValue("Location").orElseThrow() }.distinct().size)
            assertEquals(1, jdbc.sql("SELECT count(*) FROM venues WHERE name = 'Arena'").query(Int::class.java).single())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `missing or null fields are a 422 naming each field`() {
        val response = post("/api/v1/events", UUID.randomUUID().toString(), """{"title":null,"genre":"Opera"}""")
        assertEquals(422, response.statusCode(), response.body())
        val errors = json.readTree(response.body())["errors"]
        assertEquals(
            setOf("title", "startsAt", "salesOpenAt", "venueId"),
            errors.iterator().asSequence().map { it["field"].asText() }.toSet()
        )
        errors.iterator().asSequence().forEach { assertEquals("REQUIRED", it["code"].asText()) }
    }

    @Test
    fun `text and times the database cannot hold are rejected, not a 500`() {
        val venue = post("/api/v1/venues", UUID.randomUUID().toString(), """{"name":"A\u0000B","city":"Milano","country":"IT","timeZone":"Europe/Rome"}""")
        assertEquals(422, venue.statusCode(), venue.body())
        val event = post("/api/v1/events", UUID.randomUUID().toString(), """{"title":"Event","genre":"Opera","startsAt":"+999999-01-01T00:00:00Z","salesOpenAt":"2029-06-01T08:00:00Z","venueId":1}""")
        assertEquals(422, event.statusCode(), event.body())
        listOf("/api/v1/events?title=%00", "/api/v1/venues?city=%00", "/api/v1/events?fromDate=%2B999999-01-01T00:00:00Z").forEach { path ->
            val read = client.send(HttpRequest.newBuilder(URI("http://localhost:$port$path")).GET().build(), BodyHandlers.ofString())
            assertEquals(400, read.statusCode(), path)
        }
    }

    @Test
    fun `business failures are replayed with the same problem body`() {
        val key = UUID.randomUUID().toString()
        val payload = """{"title":"Event","genre":"Opera","startsAt":"2029-09-01T19:00:00Z","salesOpenAt":"2029-06-01T08:00:00Z","venueId":999}"""
        val first = post("/api/v1/events", key, payload)
        val second = post("/api/v1/events", key, payload)
        assertEquals(422, first.statusCode(), first.body())
        assertEquals(422, second.statusCode(), second.body())
        assertEquals(first.body(), second.body())
        assertEquals("/api/v1/events", json.readTree(second.body())["instance"].asText())
        assertTrue(second.headers().firstValue("Content-Type").orElse("").startsWith("application/problem+json"))
    }
}
