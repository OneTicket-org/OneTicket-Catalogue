package org.oneticket.catalogue.store

import org.oneticket.catalogue.domain.CountryCode
import org.oneticket.catalogue.domain.Venue
import org.oneticket.catalogue.domain.VenueId
import org.oneticket.catalogue.domain.VersionedVenue
import org.oneticket.catalogue.domain.VenueCursor
import org.oneticket.catalogue.domain.VenueSearch
import org.oneticket.catalogue.service.VenueRepository
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Repository
import java.time.ZoneId

@Repository
class JpaVenueRepository(private val em: EntityManager) : VenueRepository {

    override fun page(search: VenueSearch, after: VenueCursor?, size: Int): List<Venue> {
        val clauses = mutableListOf<String>()
        val params = mutableMapOf<String, Any>()
        search.city?.let {
            clauses += "lower(v.city) = lower(:city)"
            params["city"] = it
        }
        search.country?.let {
            clauses += "v.country = :country"
            params["country"] = it.value
        }
        if (after != null) {
            val comparison = if (search.descending) "<" else ">"
            clauses += "(v.name $comparison :name or (v.name = :name and v.id > :id))"
            params["name"] = requireNotNull(after.name)
            params["id"] = after.id.value
        }
        val where = if (clauses.isEmpty()) "" else " where " + clauses.joinToString(" and ")
        val direction = if (search.descending) "desc" else "asc"
        val query = em.createQuery("select v from VenueEntity v$where order by v.name $direction, v.id asc", VenueEntity::class.java)
        params.forEach { (name, value) -> query.setParameter(name, value) }
        return query.setMaxResults(size).resultList.map { it.toDomain() }
    }

    override fun find(id: VenueId): VersionedVenue? =
        em.find(VenueEntity::class.java, id.value)?.let {
            VersionedVenue(
                venue = it.toDomain(),
                version = it.version
            )
        }

    override fun save(name: String, city: String, country: CountryCode, timeZone: ZoneId): VersionedVenue {
        val entity = VenueEntity(name = name, city = city, country = country.value, timeZone = timeZone.id)
        em.persist(entity)
        val id = entity.id ?: error("id not assigned")
        return VersionedVenue(Venue(VenueId(id), name, city, country, timeZone), version = 0)
    }

    private fun VenueEntity.toDomain(): Venue = Venue(
        id = VenueId(requireNotNull(id)), name = name, city = city,
        country = CountryCode(country), timeZone = ZoneId.of(timeZone)
    )
}
