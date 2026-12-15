package org.oneticket.catalogue.service

import org.oneticket.catalogue.config.CatalogueProps
import org.oneticket.catalogue.domain.CountryCode
import org.oneticket.catalogue.domain.Event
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
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Hand-written fake of the port ([SVC-16]): only the default order, enough for the paging logic. */
private class InMemoryEventRepository(private val events: List<Event>) : EventRepository {
    val requestedSizes = mutableListOf<Int>()

    override fun page(search: EventSearch, after: EventCursor?, size: Int): List<Event> {
        requestedSizes += size
        return events.sortedWith(compareBy({ it.startsAt }, { it.id.value }))
            .filter { after == null || (it.startsAt to it.id.value) > ((after.key as SortKey.StartsAt).value to after.id.value) }
            .take(size)
    }

    override fun find(id: EventId): VersionedEvent? = events.firstOrNull { it.id == id }?.let { VersionedEvent(it, 0, 0) }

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

    @Test
    fun `reads one extra row to decide whether a next page exists`() {
        val repo = InMemoryEventRepository(events)
        val page = EventService(repo, props).list(search, null, null)
        assertEquals(listOf(1L, 2L), page.items.map { it.id.value })
        assertEquals(2, page.limit)
        assertEquals(listOf(3), repo.requestedSizes)
        assertEquals(EventCursor(SortKey.StartsAt(events[1].startsAt), EventId(2)), page.next)
    }

    @Test
    fun `the last page has no cursor and the limit is clamped`() {
        val service = EventService(InMemoryEventRepository(events), props)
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
}
