package org.oneticket.catalogue.domain

// Value types of the domain ([SVC-10]): constructing one is validating it.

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
