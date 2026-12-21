package org.oneticket.catalogue.service

import org.oneticket.catalogue.domain.CountryCode
import org.oneticket.catalogue.domain.VersionedVenue
import org.oneticket.catalogue.domain.VenueId
import org.oneticket.catalogue.domain.VenueCursor
import org.oneticket.catalogue.domain.VenuePage
import org.oneticket.catalogue.domain.VenueSearch
import org.oneticket.catalogue.config.CatalogueProps
import org.oneticket.catalogue.errors.VenueResourceNotFoundException
import org.oneticket.catalogue.errors.MalformedRequestException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.ZoneId

/** Use cases for venue data. */
@Service
class VenueService(private val venues: VenueRepository, private val props: CatalogueProps) {

    @Transactional(readOnly = true)
    fun get(id: VenueId): VersionedVenue = venues.find(id) ?: throw VenueResourceNotFoundException(id)

    @Transactional(readOnly = true)
    fun list(search: VenueSearch, after: VenueCursor?, requestedLimit: Int?): VenuePage {
        val limit = props.pagination.served(requestedLimit)
        val position = after?.let {
            if (it.name != null) it else {
                val venue = venues.find(it.id)?.venue ?: throw MalformedRequestException("Cursor venue no longer exists.")
                VenueCursor(venue.name, venue.id)
            }
        }
        val rows = venues.page(search, position, limit + 1)
        val items = rows.take(limit)
        val next = if (rows.size > limit) items.last().let { VenueCursor(it.name, it.id) } else null
        return VenuePage(items, next, limit)
    }

    /** Creates a venue; the new venue with its row version, for the 201 body and ETag ([API-17], [API-33]). */
    @Transactional
    fun create(name: String, city: String, country: CountryCode, timeZone: ZoneId): VersionedVenue =
        venues.save(name, city, country, timeZone)
}
