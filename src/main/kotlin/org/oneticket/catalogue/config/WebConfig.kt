package org.oneticket.catalogue.config

import org.springframework.context.annotation.Configuration
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.HandlerTypePredicate
import org.springframework.web.servlet.config.annotation.CorsRegistry
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

/** The single MVC configuration of the service ([API-45]: one central CORS policy). */
@Configuration
class WebConfig(private val props: CatalogueProps) : WebMvcConfigurer {

    // The version prefix is mounted once for every controller; actuator stays outside it ([API-10]).
    override fun configurePathMatch(configurer: PathMatchConfigurer) {
        configurer.addPathPrefix("/api/v1", HandlerTypePredicate.forAnnotation(RestController::class.java))
    }

    // Public reads (GET/HEAD) and creations (POST): unsafe POSTs are allowed cross-origin with an
    // `Idempotency-Key` ([API-45]); the API reads no cookies ([API-44]).
    override fun addCorsMappings(registry: CorsRegistry) {
        registry.addMapping("/api/**")
            .allowedOrigins(*props.cors.allowedOrigins.toTypedArray())
            .allowedMethods("GET", "HEAD", "POST")
            .allowedHeaders("Authorization", "Content-Type", "Idempotency-Key", "If-Match", "If-None-Match", "X-Request-Id")
            .exposedHeaders("ETag", "Location", "Retry-After", "X-Request-Id")
            .allowCredentials(false)
            .maxAge(props.cors.maxAge.toSeconds())
    }
}
