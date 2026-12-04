// implements: [A9, A18, A19, A25, T18] — PATCH-hulp: onderscheid tussen 'veld ontbreekt' en 'veld = null', strikte types, Nederlandse 400's
package nl.voorraad.product

import nl.voorraad.common.ApiException
import org.springframework.http.HttpStatus
import tools.jackson.databind.JsonNode
import java.math.BigDecimal
import java.util.UUID

fun badField(message: String, field: String) = ApiException(HttpStatus.BAD_REQUEST, "validatie", message, field)

class Body(private val node: JsonNode, allowed: Set<String>) {
    init {
        if (!node.isObject) throw badField("Ongeldige waarde", "body")
        node.propertyNames().firstOrNull { it !in allowed }?.let { throw badField("Onbekend veld", it) }
    }

    fun has(f: String) = node.has(f)

    fun text(f: String, max: Int, required: Boolean = false): String? {
        val v = node[f]
        if (v == null || v.isNull) { if (required) throw badField("Verplicht veld ontbreekt", f); return null }
        if (!v.isString) throw badField("Ongeldige waarde", f)
        val t = v.asString().trim()
        if (t.isEmpty() || t.length > max) throw badField("Verplicht, maximaal $max tekens", f)
        return t
    }

    fun int(f: String, range: IntRange): Int? {
        val v = node[f] ?: return null
        if (v.isNull) return null
        if (!v.isIntegralNumber || !v.canConvertToInt() || v.intValue() !in range) throw badField("Moet een heel getal tussen ${range.first} en ${range.last} zijn", f)
        return v.intValue()
    }

    fun decimal(f: String, message: String = "Ongeldige waarde"): BigDecimal? {
        val v = node[f] ?: return null
        if (v.isNull) return null
        return when {
            v.isNumber -> v.decimalValue()
            v.isString -> v.asString().toBigDecimalOrNull() ?: throw badField(message, f)
            else -> throw badField(message, f)
        }
    }

    fun bool(f: String): Boolean? {
        val v = node[f] ?: return null
        if (!v.isBoolean) throw badField("Ongeldige waarde", f)
        return v.booleanValue()
    }

    fun uuid(f: String, required: Boolean = false): UUID? {
        val v = node[f]
        if (v == null || v.isNull) { if (required) throw badField("Verplicht veld ontbreekt", f); return null }
        return v.takeIf { it.isString }?.asString()?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: throw badField("Ongeldige waarde", f)
    }

    fun strings(f: String, maxItems: Int, maxLen: Int): List<String>? {
        val v = node[f] ?: return null
        if (v.isNull) return emptyList()
        if (!v.isArray || v.size() > maxItems) throw badField("Maximaal $maxItems waarden", f)
        val seen = mutableSetOf<String>()
        return v.mapNotNull { e ->
            if (!e.isString) throw badField("Ongeldige waarde", f)
            val t = e.asString().trim()
            if (t.length > maxLen) throw badField("Maximaal $maxLen tekens per waarde", f)
            t.takeIf { it.isNotEmpty() && seen.add(it.lowercase()) }
        }
    }
}
