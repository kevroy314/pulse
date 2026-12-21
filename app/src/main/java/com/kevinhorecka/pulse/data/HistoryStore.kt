package com.kevinhorecka.pulse.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class Reading(
    val id: Long,
    val timestampMillis: Long,
    val bpm: Int,
    /** 0..1, as shown on the result screen. */
    val confidence: Double,
    /** Half the interquartile range of the estimates during the measurement. */
    val spread: Double = 0.0,
    val seconds: Double,
    val tag: String? = null,
)

/**
 * Past readings, kept in one small JSON file in the app's private storage. Nothing leaves
 * the phone: the app has no network permission at all.
 */
class HistoryStore(context: Context) {
    private val file = File(context.filesDir, "history.json")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }
    private val mutex = Mutex()
    private val _readings = MutableStateFlow<List<Reading>>(emptyList())
    val readings: StateFlow<List<Reading>> = _readings.asStateFlow()

    suspend fun load() = withContext(Dispatchers.IO) {
        mutex.withLock {
            _readings.value = try {
                if (file.exists()) json.decodeFromString<List<Reading>>(file.readText()) else emptyList()
            } catch (e: Exception) {
                // Keep the unreadable file aside rather than overwrite someone's history.
                file.copyTo(File(file.parentFile, "history.corrupt-${System.currentTimeMillis()}.json"), overwrite = true)
                emptyList()
            }.sortedByDescending { it.timestampMillis }
        }
    }

    suspend fun add(reading: Reading) = mutate { listOf(reading) + it }

    suspend fun delete(id: Long) = mutate { list -> list.filterNot { it.id == id } }

    private suspend fun mutate(change: (List<Reading>) -> List<Reading>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val next = change(_readings.value).sortedByDescending { it.timestampMillis }
            // Write to a temp file and rename, so a crash mid-write cannot truncate history.
            val tmp = File(file.parentFile, "history.json.tmp")
            tmp.writeText(json.encodeToString(next))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
            _readings.value = next
        }
    }
}
