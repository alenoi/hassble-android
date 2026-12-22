package dev.eigger.hassble.ext

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Row groups of the "Extra sensors" section. The order here is the display order. */
enum class ExtGroup { GPS, ACCEL, ROUGHNESS, KNOCK, MISFIRE, DID, PID, DTC }

/** What one extra entity is. [uid] is its HA unique_id. */
data class ExtInfo(
    val uid: String,
    val group: ExtGroup,
    val name: String,
    val unit: String? = null,
    val decimals: Int? = null,
    /** OBD device of a discovered PID. Null for an entity that the config names. */
    val owner: String? = null,
)

/** Last value of one entity. A null [value] means "nothing to show". */
data class ExtValue(val value: Any?, val updatedAtMs: Long)

/** GPS state of the running trip. It has no coordinates, on purpose. */
data class GpsState(val hasFix: Boolean, val accuracyM: Float? = null, val speedMps: Float? = null)

data class ExtSnapshot(
    /** Entities that the config does not name: the discovered PIDs. */
    val found: Map<String, ExtInfo> = emptyMap(),
    val values: Map<String, ExtValue> = emptyMap(),
)

/**
 * The extra entities of the fork, in memory, for the device card (docs/FORK.md).
 * The controllers write here before they look at the HA connection, so the card
 * has values while HA is offline. Thread safe.
 */
class ExtEntityStore(private val clock: () -> Long = System::currentTimeMillis) {
    private val state = MutableStateFlow(ExtSnapshot())
    val snapshot: StateFlow<ExtSnapshot> = state.asStateFlow()

    fun found(info: ExtInfo) = state.update { it.copy(found = it.found + (info.uid to info)) }

    fun put(uid: String, value: Any?) {
        val entry = ExtValue(value, clock())
        state.update { it.copy(values = it.values + (uid to entry)) }
    }

    fun putIfAbsent(uid: String, value: Any?) {
        val entry = ExtValue(value, clock())
        state.update { if (uid in it.values) it else it.copy(values = it.values + (uid to entry)) }
    }

    fun clear() {
        state.value = ExtSnapshot()
    }

    companion object {
        /** The instance of the app: the service writes, the UI reads. */
        val shared = ExtEntityStore()
    }
}
