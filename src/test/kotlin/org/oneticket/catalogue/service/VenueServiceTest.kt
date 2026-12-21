package org.oneticket.catalogue.service

import org.oneticket.catalogue.domain.CountryCode
import org.oneticket.catalogue.domain.Venue
import org.oneticket.catalogue.domain.VenueId
import org.oneticket.catalogue.domain.VersionedVenue
import org.oneticket.catalogue.domain.VenueCursor
import org.oneticket.catalogue.domain.VenueSearch
import org.oneticket.catalogue.config.CatalogueProps
import java.time.Duration
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.assertNull

/** Hand-written fake of the port ([SVC-16]): enough to observe what the service stores. */
private class InMemoryVenueRepository : VenueRepository {
    private var nextId = 1L
    val created = mutableListOf<VersionedVenue>()

    override fun page(search: VenueSearch, after: VenueCursor?, size: Int): List<Venue> =
        created.map { it.venue }
            .filter { search.city == null || it.city.equals(search.city, ignoreCase = true) }
            .filter { search.country == null || it.country == search.country }
            .sortedWith(compareBy<Venue> { it.name }.let { if (search.descending) it.reversed() else it }.thenBy { it.id.value })
            .filter { after == null || (if (it.name == after.name) it.id.value > after.id.value
                else if (search.descending) it.name < requireNotNull(after.name) else it.name > requireNotNull(after.name)) }
            .take(size)

    override fun find(id: VenueId): VersionedVenue? = created.firstOrNull { it.venue.id == id }

    override fun save(name: String, city: String, country: CountryCode, timeZone: ZoneId): VersionedVenue {
        val venue = Venue(VenueId(nextId++), name, city, country, timeZone)
        val versioned = VersionedVenue(venue, 0)
        created += versioned
        return versioned
    }
}

// No Spring, no database: the service is a plain constructor call ([STY-80]).
class VenueServiceTest {
    private val props = CatalogueProps(CatalogueProps.Pagination(2, 3), CatalogueProps.Cors(emptyList(), Duration.ZERO))

    @Test
    fun `create stores the venue and reports a fresh row version`() {
        val repo = InMemoryVenueRepository()
        val service = VenueService(repo, props)
        val created = service.create("Teatro Regio", "Torino", CountryCode("IT"), ZoneId.of("Europe/Rome"))
        assertSame(created, repo.created.single())
        assertEquals(0, created.version)
    }

    @Test
    fun `created venues are retrievable by id`() {
        val repo = InMemoryVenueRepository()
        val service = VenueService(repo, props)
        val created = service.create("Arena", "Milano", CountryCode("IT"), ZoneId.of("Europe/Rome"))
        assertEquals(created, repo.find(created.venue.id))
        assertTrue(repo.find(VenueId(99)) == null)
    }

    @Test
    fun `venue pages use name and id and bind cursors to filters and sort`() {
        val service = VenueService(InMemoryVenueRepository(), props)
        val country = CountryCode("IT")
        val zone = ZoneId.of("Europe/Rome")
        service.create("B", "Torino", country, zone)
        service.create("A", "Torino", country, zone)
        service.create("A", "Torino", country, zone)
        val search = VenueSearch(city = "Torino", country = country)
        val first = service.list(search, null, null)
        assertEquals(listOf(2L, 3L), first.items.map { it.id.value })
        val cursor = requireNotNull(first.next).encode(search)
        assertNull(VenueCursor.decode(cursor, search.copy(descending = true)))
        assertNull(VenueCursor.decode(cursor, search.copy(city = "Milano")))
        val last = service.list(search, VenueCursor.decode(cursor, search), null)
        assertEquals(listOf(1L), last.items.map { it.id.value })
        assertNull(last.next)
    }
}
