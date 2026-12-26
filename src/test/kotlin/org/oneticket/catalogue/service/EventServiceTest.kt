package org.oneticket.catalogue.service

import org.oneticket.catalogue.config.CatalogueProps
import org.oneticket.catalogue.domain.CountryCode
import org.oneticket.catalogue.domain.Event
import org.oneticket.catalogue.domain.EventChanges
import org.oneticket.catalogue.errors.EventVersionMismatchException
import org.oneticket.catalogue.errors.SalesOpenException
import org.oneticket.catalogue.domain.EventCursor
import org.oneticket.catalogue.domain.EventFilters
import org.oneticket.catalogue.domain.EventId
import org.oneticket.catalogue.domain.EventPage
import org.oneticket.catalogue.domain.EventSearch
import org.oneticket.catalogue.domain.EventSort
import org.oneticket.catalogue.domain.SortKey
import org.oneticket.catalogue.domain.Venue
import org.oneticket.catalogue.domain.VenueId
import org.oneticket.catalogue.domain.VersionedEvent
import org.oneticket.catalogue.errors.FieldError
import org.oneticket.catalogue.errors.ValidationFailedException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Hand-written fake of the port ([SVC-16]): only the default order, enough for the paging logic. */
private class InMemoryEventRepository(initial: List<Event>) : EventRepository {
    private val stored = initial.toMutableList()
    private val venue = initial.firstOrNull()?.venue
    private var nextId = (initial.map { it.id.value }.maxOrNull() ?: 0L) + 1
    val requestedSizes = mutableListOf<Int>()
    val created = mutableListOf<VersionedEvent>()

    override fun page(search: EventSearch, after: EventCursor?, size: Int): List<Event> {
        requestedSizes += size
        return stored.sortedWith(compareBy({ it.startsAt }, { it.id.value }))
            .filter { after == null || (it.startsAt to it.id.value) > ((after.key as SortKey.StartsAt).value to after.id.value) }
            .take(size)
    }

    override fun find(id: EventId): VersionedEvent? = stored.firstOrNull { it.id == id }?.let { VersionedEvent(it, 0, 0) }

    override fun save(title: String, genre: String, startsAt: Instant, salesOpenAt: Instant, venueId: VenueId): VersionedEvent {
        requireNotNull(venue) { "the fake needs at least one seeded event to carry a venue" }
        val event = Event(EventId(nextId++), title, genre, startsAt, salesOpenAt, venue)
        stored += event
        val versioned = VersionedEvent(event, 0, 0)
        created += versioned
        return versioned
    }

    override fun findForUpdate(id: EventId): VersionedEvent? = find(id)

    override fun update(id: EventId, title: String, genre: String, startsAt: Instant, salesOpenAt: Instant, venueId: VenueId): VersionedEvent {
        val index = stored.indexOfFirst { it.id == id }
        stored[index] = stored[index].copy(title = title, genre = genre, startsAt = startsAt, salesOpenAt = salesOpenAt)
        return VersionedEvent(stored[index], 1, 0)
    }

    override fun delete(id: EventId) {
        stored.removeIf { it.id == id }
    }

    private operator fun Pair<Instant, Long>.compareTo(other: Pair<Instant, Long>): Int =
        compareValuesBy(this, other, { it.first }, { it.second })
}

// No Spring, no database: the service is a plain constructor call ([STY-80]).
class EventServiceTest {
    private val venue = Venue(VenueId(1), "Teatro Regio", "Torino", CountryCode("IT"), ZoneId.of("Europe/Rome"))
    private val events = (1L..5L).map {
        Event(EventId(it), "Event $it", "Opera", Instant.parse("2029-09-0${it}T19:00:00Z"), Instant.parse("2029-06-01T08:00:00Z"), venue)
    }
    private val props = CatalogueProps(CatalogueProps.Pagination(2, 3), CatalogueProps.Cors(emptyList(), Duration.ZERO))
    private val search = EventSearch(EventFilters(), EventSort.DEFAULT)
    private val salesOpenAt = Instant.parse("2029-06-01T08:00:00Z")
    private val clock = clockAt(salesOpenAt.minusSeconds(1))

    private fun clockAt(instant: Instant): Clock = Clock.fixed(instant, ZoneOffset.UTC)

    @Test
    fun `reads one extra row to decide whether a next page exists`() {
        val repo = InMemoryEventRepository(events)
        val page = EventService(repo, props, clock).list(search, null, null)
        assertEquals(listOf(1L, 2L), page.items.map { it.id.value })
        assertEquals(2, page.limit)
        assertEquals(listOf(3), repo.requestedSizes)
        assertEquals(EventCursor(SortKey.StartsAt(events[1].startsAt), EventId(2)), page.next)
    }

    @Test
    fun `the last page has no cursor and the limit is clamped`() {
        val service = EventService(InMemoryEventRepository(events), props, clock)
        val first = service.list(search, null, 100)
        assertEquals(3, first.limit)
        val last = service.list(search, first.next, 100)
        assertEquals(listOf(4L, 5L), last.items.map { it.id.value })
        assertNull(last.next)
    }

    @Test
    fun `a cursor only decodes for the sort and filters it was issued for`() {
        val cursor = EventCursor(SortKey.Title("La Traviata | Atto I"), EventId(7))
        val byTitle = EventSearch(EventFilters(title = "tra"), EventSort.TITLE)
        val token = cursor.encode(byTitle)
        assertEquals(cursor, EventCursor.decode(token, byTitle))
        assertEquals(cursor, EventCursor.decode(token, byTitle.copy(filters = EventFilters(title = "TRA"))))
        assertNull(EventCursor.decode(token, byTitle.copy(sort = EventSort.TITLE_DESC)))
        assertNull(EventCursor.decode(token, byTitle.copy(filters = EventFilters(title = "tos"))))
        assertNull(EventCursor.decode("%%%", byTitle))
    }

    @Test
    fun `create stores the event when sales open at or before it starts`() {
        val repo = InMemoryEventRepository(events)
        val created = EventService(repo, props, clock).create("Rigoletto", "Opera", Instant.parse("2029-10-01T19:00:00Z"), Instant.parse("2029-09-01T08:00:00Z"), VenueId(1))
        assertEquals(listOf(6L), repo.created.map { it.event.id.value })
        assertSame(created, repo.created.single())
    }

    @Test
    fun `create rejects sales opening after the event starts`() {
        val repo = InMemoryEventRepository(events)
        val service = EventService(repo, props, clock)
        val failure = runCatching {
            service.create("Rigoletto", "Opera", Instant.parse("2029-10-01T19:00:00Z"), Instant.parse("2029-10-02T08:00:00Z"), VenueId(1))
        }.exceptionOrNull() as ValidationFailedException
        val errors = requireNotNull(failure.body.properties?.get("errors")) as List<FieldError>
        assertEquals(listOf("salesOpenAt"), errors.map { it.field })
        assertEquals("OUT_OF_RANGE", errors.single().code)
        assertEquals(emptyList(), repo.created)
    }

    @Test
    fun `a cursor for the longest non-Latin title is accepted back`() {
        val byTitle = EventSearch(EventFilters(), EventSort.TITLE)
        val cursor = EventCursor(SortKey.Title("\u6f14".repeat(200)), EventId(Long.MAX_VALUE))
        assertEquals(cursor, EventCursor.decode(cursor.encode(byTitle), byTitle))
    }

    @Test
    fun `an absent filter and the text null give different cursor fingerprints`() {
        assertTrue(EventFilters().fingerprint() != EventFilters(title = "null").fingerprint())
    }

    @Test
    fun `create rejects times that differ only below the stored precision`() {
        val repo = InMemoryEventRepository(events)
        val salesOpen = Instant.parse("2029-10-01T19:00:00Z")
        val failure = runCatching {
            EventService(repo, props, clock).create("Event", "Opera", salesOpen.plusNanos(100), salesOpen, VenueId(1))
        }.exceptionOrNull()
        assertTrue(failure is ValidationFailedException)
        assertTrue(repo.created.isEmpty())
    }

    @Test
    fun `create rejects times the database cannot hold`() {
        val repo = InMemoryEventRepository(events)
        val failure = runCatching {
            EventService(repo, props, clock).create("Event", "Opera", Instant.MAX, Instant.parse("2029-06-01T08:00:00Z"), VenueId(1))
        }.exceptionOrNull()
        assertTrue(failure is ValidationFailedException)
        assertTrue(repo.created.isEmpty())
    }

    @Test
    fun `create rejects simultaneous sales opening and event start`() {
        val repo = InMemoryEventRepository(events)
        val time = Instant.parse("2029-10-01T19:00:00Z")
        val failure = runCatching { EventService(repo, props, clock).create("Event", "Opera", time, time, VenueId(1)) }.exceptionOrNull()
        assertTrue(failure is ValidationFailedException)
        assertTrue(repo.created.isEmpty())
    }

    // Boundary times with a fixed clock ([STY-81]).
    @Test
    fun `an event can be changed until the instant its sales open`() {
        val repo = InMemoryEventRepository(events)
        val updated = EventService(repo, props, clock).update(EventId(1), EventChanges(title = "New")) { true }
        assertEquals("New", updated.event.title)
        assertEquals("Opera", updated.event.genre)

        val atOpening = EventService(repo, props, clockAt(salesOpenAt))
        assertFailsWith<SalesOpenException> { atOpening.update(EventId(1), EventChanges(title = "Late")) { true } }
        assertFailsWith<SalesOpenException> { atOpening.delete(EventId(1)) { true } }
        assertEquals("New", requireNotNull(repo.find(EventId(1))).event.title)
    }

    @Test
    fun `a failed precondition or an invalid result writes nothing`() {
        val repo = InMemoryEventRepository(events)
        val service = EventService(repo, props, clock)
        assertFailsWith<EventVersionMismatchException> { service.delete(EventId(1)) { false } }
        assertFailsWith<ValidationFailedException> {
            service.update(EventId(1), EventChanges(startsAt = salesOpenAt)) { true }
        }
        assertEquals(events[0], requireNotNull(repo.find(EventId(1))).event)
    }
}
