package org.oneticket.catalogue.service

import org.oneticket.catalogue.domain.CountryCode
import org.oneticket.catalogue.domain.VersionedVenue
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.ZoneId

/** Use cases for venue data. */
@Service
class VenueService(private val venues: VenueRepository) {

    /** Creates a venue; the new venue with its row version, for the 201 body and ETag ([API-17], [API-33]). */
    @Transactional
    fun create(name: String, city: String, country: CountryCode, timeZone: ZoneId): VersionedVenue =
        venues.save(name, city, country, timeZone)
}
