package org.oneticket.catalogue.events

import org.oneticket.catalogue.errors.MalformedRequestException
import org.oneticket.catalogue.service.IdempotentPoster
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity

// Helpers shared by the event and venue handlers.

/** Bean Validation pattern for stored text: anything but U+0000, which PostgreSQL cannot hold. */
const val NO_NUL = "[^\\u0000]*"
const val NO_NUL_MESSAGE = "Must not contain the NUL character."

/** Domain constructors validate with `require`; at the HTTP boundary that is the client's mistake. */
fun <T> parsed(build: () -> T): T =
    try {
        build()
    } catch (e: IllegalArgumentException) {
        throw MalformedRequestException(e.message ?: "Invalid value.")
    }

/** Idempotent responses replay stored bytes verbatim ([API-26]); a fresh 201 carries `Location` and the ETag. */
fun IdempotentPoster.Response.toResponseEntity(): ResponseEntity<ByteArray> {
    val headers = HttpHeaders()
    location?.let { headers.location = it }
    etag?.let { headers.eTag = it }
    return ResponseEntity
        .status(status)
        .headers(headers)
        .contentType(MediaType.parseMediaType(contentType))
        .body(body)
}
