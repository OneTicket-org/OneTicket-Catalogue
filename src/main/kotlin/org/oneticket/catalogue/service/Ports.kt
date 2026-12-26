package org.oneticket.catalogue.service

import org.oneticket.catalogue.domain.CountryCode
import org.oneticket.catalogue.domain.Event
import org.oneticket.catalogue.domain.EventCursor
import org.oneticket.catalogue.domain.EventId
import org.oneticket.catalogue.domain.EventSearch
import org.oneticket.catalogue.domain.VersionedEvent
import org.oneticket.catalogue.domain.VersionedVenue
import org.oneticket.catalogue.domain.VenueId
import org.oneticket.catalogue.domain.Venue
import org.oneticket.catalogue.domain.VenueCursor
import org.oneticket.catalogue.domain.VenueSearch
import java.time.Instant
import java.time.ZoneId

/** Port of the event store ([SVC-13]); answers in domain types only ([SVC-05]). */
interface EventRepository {
    /** Up to [size] events matching [search], in its order, strictly after [after] when given. */
    fun page(search: EventSearch, after: EventCursor?, size: Int): List<Event>

    /** The event with its venue and their row versions; null when it does not exist. */
    fun find(id: EventId): VersionedEvent?

    /** Creates an event at an existing venue; the new event with its row versions, for the 201 body and ETag. */
    fun save(title: String, genre: String, startsAt: Instant, salesOpenAt: Instant, venueId: VenueId): VersionedEvent

    /**
     * Like [find], but locks the event until the transaction ends, so that concurrent writes are
     * serialised and each one checks its preconditions against the state it is going to change.
     */
    fun findForUpdate(id: EventId): VersionedEvent?

    /**
     * Overwrites the event locked by [findForUpdate]; the result carries the new row version.
     * A missing venue is a [org.oneticket.catalogue.errors.VenueNotFoundException].
     */
    fun update(id: EventId, title: String, genre: String, startsAt: Instant, salesOpenAt: Instant, venueId: VenueId): VersionedEvent

    /** Deletes the event locked by [findForUpdate]. */
    fun delete(id: EventId)
}

/** Port of the venue store ([SVC-13]); answers in domain types only ([SVC-05]). */
interface VenueRepository {
    fun page(search: VenueSearch, after: VenueCursor?, size: Int): List<Venue>
    /** The venue with its row version; null when it does not exist. */
    fun find(id: VenueId): VersionedVenue?

    /** Creates a venue; the new venue with its row version, for the 201 body and ETag ([API-17], [API-33]). */
    fun save(name: String, city: String, country: CountryCode, timeZone: ZoneId): VersionedVenue
}

/**
 * Durable store of client Idempotency-Keys ([API-23]--[API-27]): a key is claimed atomically, bound to
 * a request fingerprint so a changed body is a 422 ([API-26]), and finished with the complete response
 * of the first request so retries replay it ([API-25]). Keys are retained 24 hours ([API-27]).
 */
interface IdempotencyKeyStore {
    /**
     * Atomically claims [key] for [fingerprint] ([API-25]). Returns `null` on a fresh claim: the caller
     * executes the operation and stores its response with [finish]; [Replay] for a finished key whose
     * fingerprint matches: return the stored response without re-executing; [KeyInUse] while a claim
     * is still running; [KeyReused] when the same key carries a different fingerprint ([API-26]).
     */
    fun claim(key: String, fingerprint: String): ClaimOutcome?

    /** Stores the complete response of the first request under its claimed key. */
    fun finish(key: String, status: Int, body: String)
}

/** Outcome of [IdempotencyKeyStore.claim]. */
sealed interface ClaimOutcome {
    /** A finished key: replay the stored response without re-executing ([API-25]). */
    data class Replay(val status: Int, val body: String) : ClaimOutcome

    /** The key is still being processed by another request: 409 IDEMPOTENCY_KEY_IN_USE. */
    object KeyInUse : ClaimOutcome

    /** The key was finished with a different request: 422 IDEMPOTENCY_KEY_REUSED ([API-26]). */
    object KeyReused : ClaimOutcome
}
