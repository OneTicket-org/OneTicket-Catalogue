package org.oneticket.catalogue.domain

import java.time.Instant
import java.util.Locale

// Value types of the domain ([SVC-10]): constructing one is validating it.

/**
 * Instants the service accepts: four-digit ISO 8601 years, with a day of margin so that a venue offset
 * cannot push a rendered value past them. PostgreSQL rejects values far outside this range.
 */
val SUPPORTED_INSTANTS: ClosedRange<Instant> =
    Instant.parse("0001-01-02T00:00:00Z")..Instant.parse("9999-12-31T00:00:00Z")

/** PostgreSQL text cannot hold U+0000. */
fun String.hasNulCharacter(): Boolean = indexOf('\u0000') >= 0

/** A free-text filter: 1 to [max] characters, storable; an absent one is fine. */
internal fun requireFilterText(name: String, value: String?, max: Int) {
    if (value == null) return
    require(value.length in 1..max) { "$name must be 1 to $max characters long." }
    require(!value.hasNulCharacter()) { "$name must not contain the NUL character." }
}

/** ISO 3166-1 alpha-2 country code ([API-54]); constructing one is validating it ([SVC-10], [API-49]). */
@JvmInline
value class CountryCode(val value: String) {
    init {
        require(value in COUNTRIES) { "country must be an ISO 3166-1 alpha-2 code such as IT." }
    }

    private companion object {
        val COUNTRIES = Locale.getISOCountries().toSet()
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
