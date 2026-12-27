package com.mapbox.maps.extension.style.expressions.generated

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive

/** Nova Lite: only the few expressions Nova uses (a property of the feature, a fixed text, joined text). */
class Expression internal constructor(internal val eval: (JsonObject?) -> String?) {
    companion object {
        @JvmStatic
        fun get(key: String): Expression = Expression { props -> text(props?.get(key)) }

        @JvmStatic
        fun literal(s: String): Expression = Expression { s }

        @JvmStatic
        fun literal(d: Double): Expression = Expression { fmt(d) }

        @JvmStatic
        fun concat(vararg parts: Expression): Expression = Expression { props ->
            val sb = StringBuilder()
            for (p in parts) sb.append(p.eval(props) ?: "")
            sb.toString()
        }

        internal fun fmt(d: Double): String = if (d == Math.floor(d) && Math.abs(d) < 1e15) d.toLong().toString() else d.toString()

        internal fun text(e: JsonElement?): String? {
            if (e == null || e.isJsonNull) return null
            if (e is JsonPrimitive) {
                if (e.isNumber) return fmt(e.asDouble)
                return e.asString
            }
            return e.toString()
        }
    }
}
