package org.oneticket.catalogue.domain

import java.nio.charset.StandardCharsets.UTF_8
import java.util.Base64

data class VenueSearch(val city: String? = null, val country: CountryCode? = null, val descending: Boolean = false) {
    init {
        require(city == null || city.length in 1..100) { "city must be 1 to 100 characters long." }
    }

    internal fun fingerprint(): String = EventFilters(city = city, country = country).fingerprint()
}

data class VenueCursor(val name: String?, val id: VenueId) {
    fun encode(search: VenueSearch): String {
        val payload = "${search.descending}|${search.fingerprint()}|${id.value}"
        return Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray(UTF_8))
    }

    companion object {
        fun decode(token: String, search: VenueSearch): VenueCursor? {
            if (token.length > 512) return null
            val payload = runCatching { String(Base64.getUrlDecoder().decode(token), UTF_8) }.getOrNull() ?: return null
            val parts = payload.split("|")
            if (parts.size != 3 || parts[0] != search.descending.toString() || parts[1] != search.fingerprint()) return null
            val id = parts[2].toLongOrNull()?.takeIf { it > 0 }?.let(::VenueId) ?: return null
            return VenueCursor(null, id)
        }
    }
}

data class VenuePage(val items: List<Venue>, val next: VenueCursor?, val limit: Int)
