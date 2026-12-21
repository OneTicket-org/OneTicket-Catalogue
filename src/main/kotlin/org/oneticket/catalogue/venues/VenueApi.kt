package org.oneticket.catalogue.venues

import org.oneticket.catalogue.domain.CountryCode
import org.oneticket.catalogue.domain.Venue
import org.oneticket.catalogue.errors.MalformedRequestException
import org.oneticket.catalogue.events.etagOf
import org.oneticket.catalogue.service.IdempotentPoster
import org.oneticket.catalogue.service.VenueService
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import java.net.URI
import java.time.ZoneId

// Wire DTOs of the contract, versioned with the API ([SVC-06]).

data class VenueDto(
    val id: Long,
    val name: String,
    val city: String,
    val country: String,
    val timeZone: String
)

fun Venue.toDto(): VenueDto = VenueDto(
    id = id.value,
    name = name,
    city = city,
    country = country.value,
    timeZone = timeZone.id
)

/**
 * `createVenue` body ([API-23]). `country` is an ISO 3166-1 alpha-2 code ([API-54]); `timeZone` a
 * valid IANA region name.
 */
data class VenueInputDto(
    @field:NotBlank
    @field:Size(min = 1, max = 200)
    val name: String,
    @field:NotBlank
    @field:Size(min = 1, max = 100)
    val city: String,
    @field:NotNull
    @field:Pattern(regexp = "^[A-Z]{2}\$", message = "Must be an ISO 3166-1 alpha-2 code.")
    val country: String,
    @field:NotBlank
    @field:Size(min = 1, max = 64)
    val timeZone: String
)

/** Venue endpoints; `/api/v1` is mounted once by `WebConfig` ([API-10]). Thin handlers ([SVC-02]). */
@RestController
@RequestMapping("/venues")
class VenueController(private val service: VenueService, private val poster: IdempotentPoster) {

    /**
     * `createVenue`: public ([ADR-0002]); idempotent via `Idempotency-Key` ([API-23]) — a finished
     * request replays its stored response, one still running answers 409, and the same key with a
     * different body answers 422 ([API-25]..[API-28]). The 201 points at the new resource and
     * carries its strong ETag ([API-17], [API-33]).
     */
    @PostMapping(produces = [MediaType.APPLICATION_JSON_VALUE])
    fun create(
        @RequestHeader("Idempotency-Key") key: String,
        @RequestBody @Valid input: VenueInputDto
    ): ResponseEntity<ByteArray> = poster.run(key, "/venues", input) {
        val created = service.create(
            name = input.name,
            city = input.city,
            country = parsed { CountryCode(input.country) },
            timeZone = parsed { ZoneId.of(input.timeZone) }
        )
        IdempotentPoster.Success(
            resource = created.venue.toDto(),
            location = URI.create("/api/v1/venues/${created.venue.id.value}"),
            etag = etagOf(0)
        )
    }
        .let(::postResponse)

    /** Domain constructors validate with `require`; at the HTTP boundary that is the client's mistake. */
    private fun <T> parsed(build: () -> T): T =
        try {
            build()
        } catch (e: IllegalArgumentException) {
            throw MalformedRequestException(e.message ?: "Invalid value.")
        }

    /** Idempotent responses replay stored bytes verbatim ([API-26]); a fresh 201 carries `Location` and the ETag. */
    private fun postResponse(response: IdempotentPoster.Response): ResponseEntity<ByteArray> {
        val headers = HttpHeaders()
        response.location?.let { headers.location = it }
        response.etag?.let { headers.eTag = it }
        return ResponseEntity
            .status(response.status)
            .headers(headers)
            .contentType(MediaType.parseMediaType(response.contentType))
            .body(response.body)
    }
}
