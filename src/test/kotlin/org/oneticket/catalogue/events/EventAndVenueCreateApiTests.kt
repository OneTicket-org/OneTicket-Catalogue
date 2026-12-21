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
            INSERT INTO venues (id, name, city, country, time_zone) VALUES
              (1, 'Teatro Regio', 'Torino', 'IT', 'Europe/Rome')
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
}
