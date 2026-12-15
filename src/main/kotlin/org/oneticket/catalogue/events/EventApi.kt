package org.oneticket.catalogue.events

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
import org.oneticket.catalogue.errors.MalformedRequestException
import org.oneticket.catalogue.service.EventService
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.OffsetDateTime

// Wire DTOs of the contract, versioned with the API ([SVC-06]).

data class VenueRefDto(val id: Long, val name: String, val city: String, val country: String, val timeZone: String)

data class EventDto(
    val id: Long,
    val title: String,
    val genre: String,
    val startsAt: OffsetDateTime,
    val salesOpenAt: OffsetDateTime,
    val venue: VenueRefDto
)

data class EventPageDto(val items: List<EventDto>, val nextCursor: String?, val limit: Int)

/**
 * Times leave with the venue's offset in force at that instant: mandatory for `startsAt` ([API-55]);
 * `salesOpenAt` only needs an explicit offset ([API-05]) and clients ignore which one ([API-56]).
 */
fun Event.toDto(): EventDto = EventDto(
    id = id.value,
    title = title,
    genre = genre,
    startsAt = startsAt.atZone(venue.timeZone).toOffsetDateTime(),
    salesOpenAt = salesOpenAt.atZone(venue.timeZone).toOffsetDateTime(),
    venue = VenueRefDto(venue.id.value, venue.name, venue.city, venue.country.value, venue.timeZone.id)
)

/** Event endpoints; `/api/v1` is mounted once by `WebConfig` ([API-10]). Thin handlers ([SVC-02]). */
@RestController
@RequestMapping("/events")
class EventController(private val service: EventService) {

    /**
     * `listEvents`: public, no token ([ADR-0002]); cacheable for minutes ([API-31]). Query parameters are
     * parsed into domain types here ([API-49]); anything unparseable is a 400 ([API-18]).
     */
    @GetMapping(produces = [MediaType.APPLICATION_JSON_VALUE])
    fun list(
        @RequestParam title: String?,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) fromDate: OffsetDateTime?,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) toDate: OffsetDateTime?,
        @RequestParam venueId: Long?,
        @RequestParam city: String?,
        @RequestParam country: String?,
        @RequestParam genre: String?,
        @RequestParam sort: String?,
        @RequestParam limit: Int?,
        @RequestParam cursor: String?
    ): ResponseEntity<EventPageDto> {
        val filters = parsed {
            EventFilters(
                fromDate = fromDate?.toInstant(),
                toDate = toDate?.toInstant(),
                title = title,
                venueId = venueId?.let(::VenueId),
                city = city,
                country = country?.let { CountryCode(it) },
                genre = genre
            )
        }
        val order = if (sort == null) EventSort.DEFAULT
        else EventSort.parse(sort) ?: throw MalformedRequestException(
            "sort must be one of ${EventSort.entries.joinToString { it.wireName }}."
        )
        if (limit != null && limit < 1) throw MalformedRequestException("limit must be at least 1.")
        val search = EventSearch(filters, order)
        val after = cursor?.let {
            EventCursor.decode(it, search)
                ?: throw MalformedRequestException("cursor is not a nextCursor issued for this query.")
        }

        val page = service.list(search, after, limit)
        val body = EventPageDto(page.items.map { it.toDto() }, page.next?.encode(search), page.limit)
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, PUBLIC_READ_CACHE).body(body)
    }

    /**
     * `getEvent`: public ([ADR-0002]), cacheable for minutes ([API-31]); `If-None-Match` matching the
     * current ETag answers 304 with an empty body ([API-32], [API-34]).
     */
    @GetMapping("/{eventId}", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun get(
        @PathVariable eventId: Long,
        @RequestHeader(HttpHeaders.IF_NONE_MATCH, required = false) ifNoneMatch: String?
    ): ResponseEntity<EventDto> {
        val id = parsed { EventId(eventId) }
        val found = service.get(id)
        val etag = eventEtagOf(found.version, found.venueVersion)
        val headers = HttpHeaders()
        headers.eTag = etag
        headers.cacheControl = PUBLIC_READ_CACHE
        if (matchesIfNoneMatch(ifNoneMatch, etag)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).headers(headers).build()
        }
        return ResponseEntity.ok().headers(headers).body(found.event.toDto())
    }

    /** Domain constructors validate with `require`; at the HTTP boundary that is the client's mistake. */
    private fun <T> parsed(build: () -> T): T =
        try {
            build()
        } catch (e: IllegalArgumentException) {
            throw MalformedRequestException(e.message ?: "Invalid query parameter.")
        }
}
