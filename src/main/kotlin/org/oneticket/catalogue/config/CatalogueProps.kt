package org.oneticket.catalogue.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Typed, validated configuration ([STY-12], [OPS-21], [OPS-22]): an invalid value stops the boot.
 * The values themselves are operational and live in `application.properties` ([OPS-26]).
 */
@ConfigurationProperties(prefix = "catalogue")
data class CatalogueProps(val pagination: Pagination, val cors: Cors) {

    data class Pagination(val defaultLimit: Int, val maxLimit: Int) {
        init {
            require(defaultLimit >= 1) { "catalogue.pagination.default-limit must be at least 1, was $defaultLimit" }
            require(maxLimit >= defaultLimit) {
                "catalogue.pagination.max-limit ($maxLimit) must not be below default-limit ($defaultLimit)"
            }
        }

        /** The page size actually served: the default when none is requested, clamped to the maximum ([API-37]). */
        fun served(requested: Int?): Int = minOf(requested ?: defaultLimit, maxLimit)
    }

    /**
     * Origins allowed to call the API from a browser ([API-45]): exact origins, different in dev and prod,
     * never `*`. Comma-separated in `CATALOGUE_CORS_ALLOWED_ORIGINS` (relaxed binding).
     */
    data class Cors(val allowedOrigins: List<String>, val maxAge: Duration) {
        init {
            require(allowedOrigins.none { it.contains('*') }) {
                "catalogue.cors.allowed-origins must list exact origins, was $allowedOrigins"
            }
            require(!maxAge.isNegative) { "catalogue.cors.max-age must not be negative, was $maxAge" }
        }
    }
}
