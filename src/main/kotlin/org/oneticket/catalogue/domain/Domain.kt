package org.oneticket.catalogue.domain

import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.time.ZoneId
import java.util.Base64
import java.util.zip.CRC32

// Domain types of venues and events ([SVC-06], [SVC-11]): no JSON, no SQL.

data class Venue(val id: VenueId, val name: String, val city: String, val country: CountryCode, val timeZone: ZoneId) {
    init {
        requireLength("name", name, 200)
        requireLength("city", city, 100)
    }
}

data class Event(
    val id: EventId,
    val title: String,
    val genre: String,
    val startsAt: Instant,
    val salesOpenAt: Instant,
    val venue: Venue
) {
    init {
        requireLength("title", title, 200)
        requireLength("genre", genre, 50)
        require(salesOpenAt.isBefore(startsAt)) { "salesOpenAt must be earlier than startsAt." }
    }
}

private fun requireLength(name: String, value: String, max: Int) =
    require(value.length in 1..max) { "$name must be 1 to $max characters long." }

/** The fields a write changes on an existing event; null keeps the current value. */
data class EventChanges(
    val title: String? = null,
    val genre: String? = null,
    val startsAt: Instant? = null,
    val salesOpenAt: Instant? = null,
    val venueId: VenueId? = null
)

data class VersionedVenue(val venue: Venue, val version: Long)

/**
 * An event as read on its own, with the row versions of the event and of its venue: the representation
 * embeds venue data (name, time zone that sets the `startsAt` offset), so a change to either alters it.
 */
data class VersionedEvent(val event: Event, val version: Long, val venueVersion: Long)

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
        require(fromDate == null || fromDate in SUPPORTED_INSTANTS) { "fromDate is out of the supported range." }
        require(toDate == null || toDate in SUPPORTED_INSTANTS) { "toDate is out of the supported range." }
        requireFilterText("title", title, 200)
        requireFilterText("city", city, 100)
        requireFilterText("genre", genre, 50)
    }

    /** Identifies the filters a cursor was issued for, so it cannot be replayed on another query. */
    fun fingerprint(): String {
        val canonical = listOf(fromDate, toDate, title?.lowercase(), venueId?.value, city?.lowercase(), country?.value, genre?.lowercase())
            // An absent filter is empty (no filter can be), so it never collides with the text "null".
            .joinToString("\u0000") { it?.toString().orEmpty() }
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
        // A 200-character title can take 600 UTF-8 bytes, about 850 characters once encoded.
        const val MAX_TOKEN_LENGTH = 1024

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
            val key = if (search.sort.byTitle) {
                SortKey.Title(value.takeUnless { it.hasNulCharacter() } ?: return null)
            } else {
                val instant = runCatching { Instant.parse(value) }.getOrNull()
                SortKey.StartsAt(instant?.takeIf { it in SUPPORTED_INSTANTS } ?: return null)
            }
            return EventCursor(key, eventId)
        }
    }
}

data class EventPage(val items: List<Event>, val next: EventCursor?, val limit: Int)
