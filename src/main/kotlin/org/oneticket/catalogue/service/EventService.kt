package org.oneticket.catalogue.service

import org.oneticket.catalogue.config.CatalogueProps
import org.oneticket.catalogue.domain.EventCursor
import org.oneticket.catalogue.domain.EventId
import org.oneticket.catalogue.domain.EventPage
import org.oneticket.catalogue.domain.EventSearch
import org.oneticket.catalogue.domain.EventSort
import org.oneticket.catalogue.domain.SUPPORTED_INSTANTS
import org.oneticket.catalogue.domain.VenueId
import org.oneticket.catalogue.domain.VersionedEvent
import org.oneticket.catalogue.errors.EventNotFoundException
import org.oneticket.catalogue.errors.ApiException
import org.oneticket.catalogue.errors.FieldError
import org.oneticket.catalogue.errors.ValidationFailedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.temporal.ChronoUnit

@Service
class EventService(private val events: EventRepository, private val props: CatalogueProps) {

    /**
     * One page of the event list: the limit is clamped by configuration ([API-37]); one extra row is
     * read to know whether a next page exists, so the last page has no cursor ([API-38]).
     */
    @Transactional(readOnly = true)
    fun list(search: EventSearch, after: EventCursor?, requestedLimit: Int?): EventPage {
        val limit = props.pagination.served(requestedLimit)
        val rows = events.page(search, after, limit + 1)
        val items = rows.take(limit)
        val next = if (rows.size > limit) EventCursor.after(items.last(), search.sort) else null
        return EventPage(items, next, limit)
    }

    /** One event; [EventNotFoundException] (404 EVENT_NOT_FOUND) when absent. */
    @Transactional(readOnly = true)
    fun get(id: EventId): VersionedEvent = events.find(id) ?: throw EventNotFoundException(id)

    /**
     * Creates an event at an existing venue. [salesOpenAt] must precede [startsAt] ([SVC-11]);
     * a violation is 422 VALIDATION_FAILED. The venue's existence is
     * enforced by the store ([VenueNotFoundException], 422 VENUE_NOT_FOUND).
     */
    @Transactional(noRollbackFor = [ApiException::class])
    fun create(title: String, genre: String, startsAt: Instant, salesOpenAt: Instant, venueId: VenueId): VersionedEvent {
        val unsupported = listOf("startsAt" to startsAt, "salesOpenAt" to salesOpenAt)
            .filter { (_, instant) -> instant !in SUPPORTED_INSTANTS }
            .map { (field, _) -> FieldError(field, "OUT_OF_RANGE", "Out of the supported range.") }
        if (unsupported.isNotEmpty()) throw ValidationFailedException(unsupported)

        // PostgreSQL keeps microseconds: compare and store what will be read back, or two instants that
        // differ only below that would be stored as equal and make the event unreadable.
        val start = startsAt.truncatedTo(ChronoUnit.MICROS)
        val salesOpen = salesOpenAt.truncatedTo(ChronoUnit.MICROS)
        if (!salesOpen.isBefore(start)) {
            throw ValidationFailedException(listOf(FieldError("salesOpenAt", "OUT_OF_RANGE", "Must be earlier than startsAt.")))
        }
        return events.save(title, genre, start, salesOpen, venueId)
    }
}
