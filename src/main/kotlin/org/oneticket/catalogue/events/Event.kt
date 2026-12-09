package org.oneticket.catalogue.events

import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.time.ZoneId
import java.util.Base64
import java.util.zip.CRC32

// Domain types of the event list ([SVC-06], [SVC-11]): no JSON, no SQL.

/** ISO 3166-1 alpha-2 country code ([API-54]); constructing one is validating it ([SVC-10], [API-49]). */
@JvmInline
value class CountryCode(val value: String) {
    init {
        require(PATTERN.matches(value)) { "country must be an ISO 3166-1 alpha-2 code such as IT." }
    }

    private companion object {
        val PATTERN = Regex("^[A-Z]{2}$")
    }
}

/** Database id of a venue; ids start at 1. */
@JvmInline
value class VenueId(val value: Long) {
    init {
        require(value >= 1) { "venueId must be at least 1." }
    }
}

/** Database id of an event; ids start at 1. */
@JvmInline
value class EventId(val value: Long) {
    init {
        require(value >= 1) { "eventId must be at least 1." }
    }
}

data class Venue(val id: VenueId, val name: String, val city: String, val country: CountryCode, val timeZone: ZoneId)

data class Event(
    val id: EventId,
    val title: String,
    val genre: String,
    val startsAt: Instant,
    val salesOpenAt: Instant,
    val venue: Venue
)

/** Whitelisted sort orders of the event list ([API-35]); ties are always broken by ascending id. */
enum class EventSort(val wireName: String, val byTitle: Boolean, val descending: Boolean) {
    STARTS_AT("startsAt", byTitle = false, descending = false),
    STARTS_AT_DESC("-startsAt", byTitle = false, descending = true),
    TITLE("title", byTitle = true, descending = false),
    TITLE_DESC("-title", byTitle = true, descending = true);

    companion object {
        val DEFAULT = STARTS_AT

        fun parse(wireName: String): EventSort? = entries.firstOrNull { it.wireName == wireName }
    }
}

/**
 * Optional filters of the event list, combined with AND. Dates compare instants: the caller's offset
 * does not matter ([API-55]). `fromDate` is inclusive, `toDate` exclusive.
 */
data class EventFilters(
    val fromDate: Instant? = null,
    val toDate: Instant? = null,
    val title: String? = null,
    val venueId: VenueId? = null,
    val city: String? = null,
    val country: CountryCode? = null,
    val genre: String? = null
) {
    init {
        if (fromDate != null && toDate != null) require(!toDate.isBefore(fromDate)) { "toDate must not precede fromDate." }
        requireLength("title", title, 200)
        requireLength("city", city, 100)
        requireLength("genre", genre, 50)
    }

    private fun requireLength(name: String, value: String?, max: Int) {
        if (value != null) require(value.length in 1..max) { "$name must be 1 to $max characters long." }
    }

    /** Identifies the filters a cursor was issued for, so it cannot be replayed on another query. */
    fun fingerprint(): String {
        val canonical = listOf(fromDate, toDate, title?.lowercase(), venueId?.value, city?.lowercase(), country?.value, genre?.lowercase())
            .joinToString("\u0000")
        return CRC32().apply { update(canonical.toByteArray(UTF_8)) }.value.toString(16)
    }
}

data class EventSearch(val filters: EventFilters, val sort: EventSort)

/** Value of the sort field of the last event of a page. */
sealed interface SortKey {
    data class StartsAt(val value: Instant) : SortKey
    data class Title(val value: String) : SortKey
}

/** Keyset position: the page continues strictly after (`key`, `id`) in the search's order ([API-35]). */
data class EventCursor(val key: SortKey, val id: EventId) {

    /**
     * The opaque token handed to clients ([API-36], [STY-71]): base64 of `sort|filters|id|key`, bound
     * to the sort and filters it was issued for.
     */
    fun encode(search: EventSearch): String {
        val value = when (key) {
            is SortKey.StartsAt -> key.value.toString()
            is SortKey.Title -> key.value
        }
        val payload = "${search.sort.wireName}|${search.filters.fingerprint()}|${id.value}|$value"
        return Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray(UTF_8))
    }

    companion object {
        private const val MAX_TOKEN_LENGTH = 512

        fun after(last: Event, sort: EventSort): EventCursor =
            EventCursor(if (sort.byTitle) SortKey.Title(last.title) else SortKey.StartsAt(last.startsAt), last.id)

        /** Null when the token is not one this service issued for exactly this search. */
        fun decode(token: String, search: EventSearch): EventCursor? {
            if (token.length > MAX_TOKEN_LENGTH) return null
            val payload = runCatching { String(Base64.getUrlDecoder().decode(token), UTF_8) }.getOrNull() ?: return null
            val parts = payload.split("|", limit = 4)
            if (parts.size != 4) return null
            val (sort, fingerprint, id, value) = parts
            if (sort != search.sort.wireName || fingerprint != search.filters.fingerprint()) return null
            val eventId = id.toLongOrNull()?.takeIf { it >= 1 }?.let(::EventId) ?: return null
            val key = if (search.sort.byTitle) SortKey.Title(value)
            else SortKey.StartsAt(runCatching { Instant.parse(value) }.getOrNull() ?: return null)
            return EventCursor(key, eventId)
        }
    }
}

data class EventPage(val items: List<Event>, val next: EventCursor?, val limit: Int)

/** Port of the event store ([SVC-13]); answers in domain types only ([SVC-05]). */
interface EventRepository {
    /** Up to [size] events matching [search], in its order, strictly after [after] when given. */
    fun page(search: EventSearch, after: EventCursor?, size: Int): List<Event>
}
