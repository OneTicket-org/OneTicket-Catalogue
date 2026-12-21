package org.oneticket.catalogue.service

import org.oneticket.catalogue.domain.CountryCode
import org.oneticket.catalogue.domain.Venue
import org.oneticket.catalogue.domain.VenueId
import org.oneticket.catalogue.domain.VersionedVenue
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Hand-written fake of the port ([SVC-16]): enough to observe what the service stores. */
private class InMemoryVenueRepository : VenueRepository {
    private var nextId = 1L
    val created = mutableListOf<VersionedVenue>()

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

    @Test
    fun `create stores the venue and reports a fresh row version`() {
        val repo = InMemoryVenueRepository()
        val service = VenueService(repo)
        val created = service.create("Teatro Regio", "Torino", CountryCode("IT"), ZoneId.of("Europe/Rome"))
        assertSame(created, repo.created.single())
        assertEquals(0, created.version)
    }

    @Test
    fun `created venues are retrievable by id`() {
        val repo = InMemoryVenueRepository()
        val service = VenueService(repo)
        val created = service.create("Arena", "Milano", CountryCode("IT"), ZoneId.of("Europe/Rome"))
        assertEquals(created, repo.find(created.venue.id))
        assertTrue(repo.find(VenueId(99)) == null)
    }
}
