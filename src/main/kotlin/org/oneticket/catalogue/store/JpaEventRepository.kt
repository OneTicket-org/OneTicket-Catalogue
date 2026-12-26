package org.oneticket.catalogue.store

import org.oneticket.catalogue.domain.CountryCode
import org.oneticket.catalogue.domain.Event
import org.oneticket.catalogue.domain.EventCursor
import org.oneticket.catalogue.domain.EventId
import org.oneticket.catalogue.domain.EventSearch
import org.oneticket.catalogue.domain.SortKey
import org.oneticket.catalogue.domain.Venue
import org.oneticket.catalogue.domain.VenueId
import org.oneticket.catalogue.domain.VersionedEvent
import org.oneticket.catalogue.errors.VenueNotFoundException
import org.oneticket.catalogue.service.EventRepository
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EntityManager
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.LockModeType
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.Version
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.ZoneId

// Persistence types ([SVC-06]): plain classes with `var` fields and id-based equality ([STY-35]),
// row version for optimistic locking ([STY-37]). The schema itself is owned by Flyway ([STY-38]).

@Entity
@Table(name = "venues")
class VenueEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
    var name: String,
    var city: String,
    @JdbcTypeCode(SqlTypes.CHAR) @Column(length = 2)
    var country: String,
    var timeZone: String,
    @Version var version: Long = 0
) {
    override fun equals(other: Any?): Boolean = this === other || (other is VenueEntity && id != null && id == other.id)
    override fun hashCode(): Int = javaClass.hashCode()
}

@Entity
@Table(name = "events")
class EventEntity(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
    var title: String,
    var genre: String,
    var startsAt: Instant,
    var salesOpenAt: Instant,
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "venue_id") var venue: VenueEntity,
    @Version var version: Long = 0
) {
    override fun equals(other: Any?): Boolean = this === other || (other is EventEntity && id != null && id == other.id)
    override fun hashCode(): Int = javaClass.hashCode()
}

/** One row of the event list: a JPQL DTO projection, so the venue costs no extra query ([STY-36]). */
class EventRow(
    val id: Long,
    val title: String,
    val genre: String,
    val startsAt: Instant,
    val salesOpenAt: Instant,
    val venueId: Long,
    val venueName: String,
    val venueCity: String,
    val venueCountry: String,
    val venueTimeZone: String
) {
    fun toDomain(): Event = Event(
        id = EventId(id),
        title = title,
        genre = genre,
        startsAt = startsAt,
        salesOpenAt = salesOpenAt,
        venue = Venue(VenueId(venueId), venueName, venueCity, CountryCode(venueCountry), ZoneId.of(venueTimeZone))
    )
}

/** One event with the row versions of the event and its venue, in a single query. */
class VersionedEventRow(
    id: Long,
    title: String,
    genre: String,
    startsAt: Instant,
    salesOpenAt: Instant,
    venueId: Long,
    venueName: String,
    venueCity: String,
    venueCountry: String,
    venueTimeZone: String,
    private val version: Long,
    private val venueVersion: Long
) {
    private val row = EventRow(id, title, genre, startsAt, salesOpenAt, venueId, venueName, venueCity, venueCountry, venueTimeZone)

    fun toDomain(): VersionedEvent = VersionedEvent(row.toDomain(), version, venueVersion)
}

@Repository
class JpaEventRepository(private val em: EntityManager) : EventRepository {

    override fun page(search: EventSearch, after: EventCursor?, size: Int): List<Event> {
        val where = mutableListOf<String>()
        val params = mutableMapOf<String, Any>()
        fun filter(clause: String, name: String, value: Any) {
            where += clause
            params[name] = value
        }

        val f = search.filters
        if (f.fromDate != null) filter("e.startsAt >= :fromDate", "fromDate", f.fromDate)
        if (f.toDate != null) filter("e.startsAt < :toDate", "toDate", f.toDate)
        if (f.title != null) filter("lower(e.title) like lower(:title) escape '\\'", "title", "%${likeEscaped(f.title)}%")
        if (f.venueId != null) filter("v.id = :venueId", "venueId", f.venueId.value)
        if (f.city != null) filter("lower(v.city) = lower(:city)", "city", f.city)
        if (f.country != null) filter("v.country = :country", "country", f.country.value)
        if (f.genre != null) filter("lower(e.genre) = lower(:genre)", "genre", f.genre)

        // Only whitelisted fields reach the query text ([API-35]); every value is a bound parameter.
        val sortField = if (search.sort.byTitle) "e.title" else "e.startsAt"
        val direction = if (search.sort.descending) "desc" else "asc"
        if (after != null) {
            val beyond = if (search.sort.descending) "<" else ">"
            val key: Any = when (val k = after.key) {
                is SortKey.StartsAt -> k.value
                is SortKey.Title -> k.value
            }
            where += "$sortField $beyond :afterKey or ($sortField = :afterKey and e.id > :afterId)"
            params["afterKey"] = key
            params["afterId"] = after.id.value
        }

        val jpql = buildString {
            append("select new ").append(EventRow::class.java.name)
            append("(e.id, e.title, e.genre, e.startsAt, e.salesOpenAt, v.id, v.name, v.city, v.country, v.timeZone)")
            append(" from EventEntity e join e.venue v")
            if (where.isNotEmpty()) append(where.joinToString(" and ", prefix = " where ") { "($it)" })
            append(" order by $sortField $direction, e.id asc")
        }
        val query = em.createQuery(jpql, EventRow::class.java).setMaxResults(size)
        params.forEach { (name, value) -> query.setParameter(name, value) }
        return query.resultList.map { it.toDomain() }
    }

    override fun find(id: EventId): VersionedEvent? =
        em.createQuery(
            "select new ${VersionedEventRow::class.java.name}" +
                "(e.id, e.title, e.genre, e.startsAt, e.salesOpenAt, v.id, v.name, v.city, v.country, v.timeZone, e.version, v.version)" +
                " from EventEntity e join e.venue v where e.id = :id",
            VersionedEventRow::class.java
        ).setParameter("id", id.value).resultList.firstOrNull()?.toDomain()

    override fun save(
        title: String,
        genre: String,
        startsAt: Instant,
        salesOpenAt: Instant,
        venueId: VenueId
    ): VersionedEvent {
        val venue = em.find(VenueEntity::class.java, venueId.value)
            ?: throw VenueNotFoundException(venueId)
        val entity = EventEntity(title = title, genre = genre, startsAt = startsAt, salesOpenAt = salesOpenAt, venue = venue)
        em.persist(entity)
        val id = entity.id ?: error("id not assigned")
        val created = Event(
            id = EventId(id),
            title = title,
            genre = genre,
            startsAt = startsAt,
            salesOpenAt = salesOpenAt,
            venue = Venue(
                id = VenueId(venue.id ?: venueId.value),
                name = venue.name,
                city = venue.city,
                country = CountryCode(venue.country),
                timeZone = ZoneId.of(venue.timeZone)
            )
        )
        return VersionedEvent(created, version = 0, venueVersion = venue.version)
    }

    override fun findForUpdate(id: EventId): VersionedEvent? =
        em.find(EventEntity::class.java, id.value, LockModeType.PESSIMISTIC_WRITE)?.toVersioned()

    override fun update(
        id: EventId,
        title: String,
        genre: String,
        startsAt: Instant,
        salesOpenAt: Instant,
        venueId: VenueId
    ): VersionedEvent {
        val entity = locked(id)
        val venue = em.find(VenueEntity::class.java, venueId.value)
            ?: throw VenueNotFoundException(venueId)
        entity.title = title
        entity.genre = genre
        entity.startsAt = startsAt
        entity.salesOpenAt = salesOpenAt
        entity.venue = venue
        // The new row version is assigned at flush, and the response's ETag needs it.
        em.flush()
        return entity.toVersioned()
    }

    override fun delete(id: EventId) = em.remove(locked(id))

    /** The entity already loaded (and locked) in this persistence context. */
    private fun locked(id: EventId): EventEntity =
        em.find(EventEntity::class.java, id.value) ?: error("Event ${id.value} is not locked.")

    private fun EventEntity.toVersioned(): VersionedEvent = VersionedEvent(
        event = Event(
            id = EventId(requireNotNull(id)),
            title = title,
            genre = genre,
            startsAt = startsAt,
            salesOpenAt = salesOpenAt,
            venue = Venue(
                id = VenueId(requireNotNull(venue.id)),
                name = venue.name,
                city = venue.city,
                country = CountryCode(venue.country),
                timeZone = ZoneId.of(venue.timeZone)
            )
        ),
        version = version,
        venueVersion = venue.version
    )

    private fun likeEscaped(text: String): String =
        text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
}
