package com.mapbox.bindgen

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Nova Lite: small stand-ins for the map engine's helper types, so the shared code compiles unchanged. */
class DataRef private constructor(val buffer: ByteBuffer) {
    companion object {
        @JvmStatic
        fun allocateNative(size: Int): DataRef = DataRef(ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder()))
    }
}

class Expected<E, V> private constructor(val value: V?, val error: E?) {
    val isValue: Boolean get() = error == null
    val isError: Boolean get() = error != null

    companion object {
        @JvmStatic
        fun <E, V> createValue(v: V): Expected<E, V> = Expected(v, null)

        @JvmStatic
        fun <E, V> createError(e: E): Expected<E, V> = Expected(null, e)
    }
}

class Value private constructor(private val raw: Any?) {
    val contents: Any? get() = raw

    fun toJson(): String = when (raw) {
        null -> "null"
        is String -> JSONObject.quote(raw)
        is JSONObject -> raw.toString()
        is JSONArray -> raw.toString()
        else -> raw.toString()
    }

    override fun toString(): String = toJson()

    companion object {
        @JvmStatic
        fun valueOf(s: String): Value = Value(s)

        @JvmStatic
        fun valueOf(d: Double): Value = Value(d)

        @JvmStatic
        fun valueOf(b: Boolean): Value = Value(b)

        @JvmStatic
        fun fromJson(json: String): Expected<String, Value> = try {
            Expected.createValue(Value(JSONTokener(json).nextValue()))
        } catch (e: Throwable) {
            Expected.createError(e.message ?: "bad json")
        }
    }
}
