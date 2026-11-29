package org.oneticket.catalogue

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.HandlerTypePredicate
import org.springframework.web.servlet.config.annotation.CorsRegistry
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import java.time.Clock
import java.time.Duration

/** Time is an injected port ([SVC-15]); tests replace it with `Clock.fixed(...)`. */
@Configuration
class ClockConfig {
    @Bean
    fun clock(): Clock = Clock.systemUTC()
}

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

/** The single MVC configuration of the service ([API-45]: one central CORS policy). */
@Configuration
class WebConfig(private val props: CatalogueProps) : WebMvcConfigurer {

    // The version prefix is mounted once for every controller; actuator stays outside it ([API-10]).
    override fun configurePathMatch(configurer: PathMatchConfigurer) {
        configurer.addPathPrefix("/api/v1", HandlerTypePredicate.forAnnotation(RestController::class.java))
    }

    // Only public reads exist so far: GET/HEAD. Headers per [API-45]; the API reads no cookies ([API-44]).
    override fun addCorsMappings(registry: CorsRegistry) {
        registry.addMapping("/api/**")
            .allowedOrigins(*props.cors.allowedOrigins.toTypedArray())
            .allowedMethods("GET", "HEAD")
            .allowedHeaders("Authorization", "Content-Type", "Idempotency-Key", "If-Match", "If-None-Match", "X-Request-Id")
            .exposedHeaders("ETag", "Location", "Retry-After", "X-Request-Id")
            .allowCredentials(false)
            .maxAge(props.cors.maxAge.toSeconds())
    }
}
