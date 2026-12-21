package org.oneticket.catalogue.store

import org.oneticket.catalogue.domain.CountryCode
import org.oneticket.catalogue.domain.Venue
import org.oneticket.catalogue.domain.VenueId
import org.oneticket.catalogue.domain.VersionedVenue
import org.oneticket.catalogue.service.VenueRepository
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Repository
import java.time.ZoneId

@Repository
class JpaVenueRepository(private val em: EntityManager) : VenueRepository {

    override fun find(id: VenueId): VersionedVenue? =
        em.find(VenueEntity::class.java, id.value)?.let {
            VersionedVenue(
                venue = Venue(
                    id = VenueId(it.id ?: id.value),
                    name = it.name,
                    city = it.city,
                    country = CountryCode(it.country),
                    timeZone = ZoneId.of(it.timeZone)
                ),
                version = it.version
            )
        }

    override fun save(name: String, city: String, country: CountryCode, timeZone: ZoneId): VersionedVenue {
        val entity = VenueEntity(name = name, city = city, country = country.value, timeZone = timeZone.id)
        em.persist(entity)
        val id = entity.id ?: error("id not assigned")
        return VersionedVenue(Venue(VenueId(id), name, city, country, timeZone), version = 0)
    }
}
