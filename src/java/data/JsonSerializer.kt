package de.wagnerflo.keytender.data

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.OutputStream

/** Stores one object per DataStore file as JSON. */
class JsonSerializer<T>(
    override val defaultValue: T,
    private val serializer: KSerializer<T>,
) : Serializer<T> {

    override suspend fun readFrom(input: InputStream): T =
        try {
            val text = input.readBytes().decodeToString()
            json.decodeFromString(serializer, text)
        } catch (e: IllegalArgumentException) {
            // SerializationException is an IllegalArgumentException.
            val name = serializer.descriptor.serialName
            throw CorruptionException("Cannot read $name", e)
        }

    override suspend fun writeTo(t: T, output: OutputStream) {
        val text = json.encodeToString(serializer, t)
        output.write(text.encodeToByteArray())
    }

    companion object {
        val json = Json {
            // A downgraded app can still read files written by a newer
            // version.
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
