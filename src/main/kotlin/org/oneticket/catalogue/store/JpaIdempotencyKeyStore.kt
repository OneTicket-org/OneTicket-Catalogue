package org.oneticket.catalogue.store

import org.oneticket.catalogue.service.ClaimOutcome
import org.oneticket.catalogue.service.IdempotencyKeyStore
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/**
 * Durable idempotency key store backed by the `idempotency_keys` table introduced in V2
 * ([API-23]–[API-27]). `claim` inserts the key atomically: a row that is inserted is the
 * first holder of the key and must later call [finish] to record the response so retries
 * replay it ([API-25]). Claim, business write and finish share the caller's transaction ([SVC-19]).
 */
@Repository
@Transactional(propagation = Propagation.MANDATORY)
class JpaIdempotencyKeyStore(private val jdbc: NamedParameterJdbcTemplate) : IdempotencyKeyStore {

    // Expired keys are cleaned up opportunistically on claim ([API-27]).
    private val cleanupSql = "DELETE FROM idempotency_keys WHERE expires_at <= now()"
    private val insertSql =
        "INSERT INTO idempotency_keys (key, fingerprint, state, status, body, expires_at) " +
        "VALUES (:key, :fingerprint, 'processing', 0, '', now() + interval '24 hours') " +
        "ON CONFLICT (key) DO NOTHING"
    private val lookupSql = "SELECT state, status, body, fingerprint FROM idempotency_keys WHERE key = :key"
    private val finishSql = "UPDATE idempotency_keys SET state = 'finished', status = :status, body = :body WHERE key = :key"

    override fun claim(key: String, fingerprint: String): ClaimOutcome? {
        jdbc.update(cleanupSql, emptyMap<String, Any>())
        val uuid = UUID.fromString(key)
        val inserted = jdbc.update(insertSql, mapOf("key" to uuid, "fingerprint" to fingerprint))
        if (inserted == 1) return null
        val row = jdbc.query(lookupSql, mapOf("key" to uuid)) { rs, _ ->
            KeyRow(
                state = rs.getString("state"),
                status = rs.getInt("status"),
                body = rs.getString("body"),
                fingerprint = rs.getString("fingerprint")
            )
        }.singleOrNull() ?: error("Claimed idempotency key disappeared.")
        if (row.state == "finished" && row.fingerprint == fingerprint) return ClaimOutcome.Replay(row.status, row.body)
        if (row.state == "processing") return ClaimOutcome.KeyInUse
        return ClaimOutcome.KeyReused
    }

    override fun finish(key: String, status: Int, body: String) {
        check(jdbc.update(finishSql, mapOf("key" to UUID.fromString(key), "status" to status, "body" to body)) == 1) {
            "Idempotency key was not found."
        }
    }

    private data class KeyRow(
        val state: String,
        val status: Int,
        val body: String,
        val fingerprint: String
    )
}
