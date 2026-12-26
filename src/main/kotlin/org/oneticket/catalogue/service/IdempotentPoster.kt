package org.oneticket.catalogue.service

import org.oneticket.catalogue.errors.ApiException
import org.oneticket.catalogue.errors.IdempotencyKeyInUseException
import org.oneticket.catalogue.errors.IdempotencyKeyReusedException
import org.oneticket.catalogue.errors.MalformedRequestException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.net.URI
import java.security.MessageDigest
import java.util.UUID

/**
 * Makes an unsafe POST idempotent with the `Idempotency-Key` header ([API-23]–[API-28]): the same key
 * replays the finished response instead of re-executing the use case. Concurrent claims may wait
 * for the first transaction; a key used with a different request returns 422.
 *
 * The store persists only the status code plus the response body ([SVC-19]); the headers needed to
 * rebuild a successful response (Location, ETag) travel inside that body as a JSON envelope, so a
 * replay is self-contained. The fingerprint is over the canonical JSON of the validated input, so
 * two semantically identical requests share a key even if their raw bytes differ.
 */
@Component
class IdempotentPoster(
    private val keys: IdempotencyKeyStore,
    private val json: JsonMapper
) {

    /** What a fresh, successful create produced; the orchestrator serializes [resource] into the body. */
    data class Success(val resource: Any, val location: URI, val etag: String)

    /** The complete response to send back, with the body already serialized to bytes. */
    data class Response(
        val status: Int,
        val body: ByteArray,
        val contentType: String,
        val location: URI?,
        val etag: String?
    )

    /**
     * Runs [execute] under [key], or replays what an earlier call with the same key already produced.
     *
     * @param key the client's `Idempotency-Key` (must be a UUID, else 400)
     * @param uri the request path, part of the fingerprint so a key cannot span two routes
     * @param input the validated request body, canonicalized into the fingerprint ([API-26])
     *
     * @throws MalformedRequestException the key is not a UUID
     * @throws IdempotencyKeyInUseException another request with this key is still running
     * @throws IdempotencyKeyReusedException this key was finished with a different request
     * Business failures from [execute] are stored and returned as problem responses.
     */
    @Transactional(noRollbackFor = [ApiException::class])
    fun run(key: String, uri: String, input: Any, execute: () -> Success): Response {
        requireUuid(key)
        val fingerprint = fingerprint(uri, json.writeValueAsString(input))
        return when (val claim = keys.claim(key, fingerprint)) {
            ClaimOutcome.KeyInUse -> throw IdempotencyKeyInUseException()
            ClaimOutcome.KeyReused -> throw IdempotencyKeyReusedException()
            is ClaimOutcome.Replay -> restore(claim.body)
            null -> fresh(key, uri, execute)
        }
    }

    private fun fresh(key: String, uri: String, execute: () -> Success): Response {
        val success = try {
            execute()
        } catch (ex: ApiException) {
            // A definitive failure: store it so a retry replays the same problem, not a re-run.
            val stored = envelope(ex.statusCode.value(), null, null, problem(ex, uri))
            keys.finish(key, ex.statusCode.value(), stored)
            return restore(stored)
        }
        val content = json.writeValueAsString(success.resource)
        keys.finish(key, 201, envelope(201, success.location.toString(), success.etag, json.readTree(content)))
        return Response(
            status = 201,
            body = content.toByteArray(Charsets.UTF_8),
            contentType = JSON,
            location = success.location,
            etag = success.etag
        )
    }

    private fun restore(stored: String): Response {
        val envelope = json.treeToValue(json.readTree(stored), Envelope::class.java)
            ?: throw MalformedRequestException("The stored idempotency response cannot be read.")
        val status = envelope.status
        return Response(
            status = status,
            body = json.writeValueAsBytes(envelope.body),
            contentType = if (status < 400) JSON else PROBLEM_JSON,
            location = envelope.location?.let(URI::create),
            etag = envelope.etag
        )
    }

    /** The JSON envelope persisted in the store's body column; it rebuilds the response's headers. */
    private data class Envelope(
        val status: Int,
        val location: String?,
        val etag: String?,
        val body: JsonNode
    )

    private fun envelope(status: Int, location: String?, etag: String?, body: JsonNode): String =
        json.writeValueAsString(Envelope(status, location, etag, body))

    /** The problem document as the advice would send it, `instance` included ([OPS-12]). */
    private fun problem(ex: ApiException, uri: String): JsonNode {
        ex.body.instance = URI.create("$API_PREFIX$uri")
        return json.readTree(json.writeValueAsString(ex.body))
    }

    private fun requireUuid(key: String) {
        try {
            require(UUID.fromString(key).toString().equals(key, ignoreCase = true))
        } catch (ignored: IllegalArgumentException) {
            throw MalformedRequestException("Idempotency-Key must be a UUID.")
        }
    }

    private fun fingerprint(uri: String, bodyJson: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest("POST\n$uri\n$bodyJson".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    companion object {
        private const val API_PREFIX = "/api/v1"
        private const val JSON = "application/json"
        private const val PROBLEM_JSON = "application/problem+json"
    }
}
