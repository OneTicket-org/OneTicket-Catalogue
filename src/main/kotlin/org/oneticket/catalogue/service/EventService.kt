package org.oneticket.catalogue.service

import org.oneticket.catalogue.config.CatalogueProps
import org.oneticket.catalogue.domain.EventChanges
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
import org.oneticket.catalogue.errors.EventVersionMismatchException
import org.oneticket.catalogue.errors.SalesOpenException
import org.oneticket.catalogue.errors.FieldError
import org.oneticket.catalogue.errors.ValidationFailedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

@Service
class EventService(
    private val events: EventRepository,
    private val props: CatalogueProps,
    private val clock: Clock
) {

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
        val (start, salesOpen) = validTimes(startsAt, salesOpenAt)
        return events.save(title, genre, start, salesOpen, venueId)
    }

    /**
     * Applies [changes] to an event whose sales have not opened yet (replace and patch). The row is
     * locked first ([SVC-17]), so the checks and the write see the same state: 404 EVENT_NOT_FOUND,
     * then 409 SALES_OPEN, then 412 EVENT_VERSION_MISMATCH when [precondition] rejects the current
     * versions ([API-33]), then the validation of the resulting event (422).
     */
    @Transactional
    fun update(id: EventId, changes: EventChanges, precondition: (VersionedEvent) -> Boolean): VersionedEvent {
        val current = editable(id, precondition).event
        val (start, salesOpen) = validTimes(
            changes.startsAt ?: current.startsAt,
            changes.salesOpenAt ?: current.salesOpenAt
        )
        return events.update(
            id = id,
            title = changes.title ?: current.title,
            genre = changes.genre ?: current.genre,
            startsAt = start,
            salesOpenAt = salesOpen,
            venueId = changes.venueId ?: current.venue.id
        )
    }

    /** Deletes an event whose sales have not opened yet; same checks and order as [update]. */
    @Transactional
    fun delete(id: EventId, precondition: (VersionedEvent) -> Boolean) {
        editable(id, precondition)
        events.delete(id)
    }

    /** The locked event, if it may still be written. Sales are open from `salesOpenAt` itself on. */
    private fun editable(id: EventId, precondition: (VersionedEvent) -> Boolean): VersionedEvent {
        val found = events.findForUpdate(id) ?: throw EventNotFoundException(id)
        val event = found.event
        if (!clock.instant().isBefore(event.salesOpenAt)) {
            throw SalesOpenException(id, event.salesOpenAt.atZone(event.venue.timeZone).toOffsetDateTime())
        }
        if (!precondition(found)) throw EventVersionMismatchException(id)
        return found
    }

    /** The two instants as they will be stored; 422 VALIDATION_FAILED when they are not acceptable. */
    private fun validTimes(startsAt: Instant, salesOpenAt: Instant): Pair<Instant, Instant> {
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
        return start to salesOpen
    }
}
