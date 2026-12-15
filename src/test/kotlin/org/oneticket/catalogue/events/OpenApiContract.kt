package org.oneticket.catalogue.events

import org.yaml.snakeyaml.Yaml
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** The committed OpenAPI contract `docs/catalogue_api.yaml`, the source of truth of the API ([STY-73]). */
class OpenApiContract(private val root: Map<String, Any?>) {

    @Suppress("UNCHECKED_CAST")
    private fun Any?.map(): Map<String, Any?> = this as? Map<String, Any?> ?: emptyMap()

    @Suppress("UNCHECKED_CAST")
    private fun Any?.list(): List<Any?> = this as? List<Any?> ?: emptyList()

    private val paths = root["paths"].map()
    private val components = root["components"].map()

    /** Operations as (method, path, operation). */
    val operations: List<Triple<String, String, Map<String, Any?>>> =
        paths.flatMap { (path, item) ->
            item.map().filterKeys { it in HTTP_METHODS }.map { (method, op) -> Triple(method, path, op.map()) }
        }

    fun hasOperation(method: String, path: String): Boolean = operations.any { it.first == method && it.second == path }

    /** Every violation of the documentation rules of http-api.md: operationId, descriptions, examples. */
    fun violations(): List<String> {
        val found = mutableListOf<String>()
        operations.forEach { (method, path, op) ->
            val where = "$method $path"
            if (op["operationId"] !is String) found += "$where: no operationId"
            if (op["description"] !is String) found += "$where: no description"
            op["parameters"].list().forEach { checkParameter(it.map(), where, found) }
        }
        components["parameters"].map().forEach { (name, p) -> checkParameter(p.map(), "parameter $name", found) }
        components["schemas"].map().forEach { (name, s) -> checkSchema(s.map(), "schema $name", found) }
        val ids = operations.mapNotNull { it.third["operationId"] as? String }
        ids.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.forEach { found += "duplicate operationId $it" }
        return found
    }

    private fun checkParameter(p: Map<String, Any?>, where: String, found: MutableList<String>) {
        if ("\$ref" in p) return
        val name = "$where parameter ${p["name"]}"
        if (p["description"] !is String) found += "$name: no description"
        if ("example" !in p && "examples" !in p) found += "$name: no example"
    }

    private fun checkSchema(s: Map<String, Any?>, where: String, found: MutableList<String>) {
        if (s["description"] !is String) found += "$where: no description"
        s["properties"].map().forEach { (prop, schema) ->
            val ps = schema.map()
            if ("\$ref" !in ps && ps["description"] !is String) found += "$where.$prop: no description"
        }
    }

    companion object {
        private val HTTP_METHODS = setOf("get", "put", "post", "delete", "patch", "head", "options", "trace")

        fun load(): OpenApiContract = File("docs/catalogue_api.yaml").reader().use { OpenApiContract(Yaml().load(it)) }
    }
}

class OpenApiContractTest {
    @Test
    fun `every operation has an operationId and every parameter and schema a description`() {
        val violations = OpenApiContract.load().violations()
        assertTrue(violations.isEmpty(), violations.joinToString("\n"))
    }
}
