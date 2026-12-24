package com.example.data.sync.events

import kotlinx.serialization.json.JsonElement

/** JVM test double: no DataStore. */
class InMemoryEvtCfgStore(var cfg: EvtCfg = EvtCfg(), var pendingPurgeDev: String? = null) : EvtCfgStore {
    override suspend fun read(): EvtCfg = cfg
    override suspend fun savePush(fullPushAt: Long, fileCounts: Map<String, JsonElement>, pushBlocked: Map<String, JsonElement>) {
        cfg = cfg.copy(fullPushAt = fullPushAt, fileCounts = LinkedHashMap(fileCounts), pushBlocked = LinkedHashMap(pushBlocked))
    }
    override suspend fun saveFullPushAt(ts: Long) { cfg = cfg.copy(fullPushAt = ts) }
    override suspend fun savePull(fileRevs: Map<String, JsonElement>, badRevs: Map<String, JsonElement>, lastPullAt: Long, fullScanAt: Long, fileCounts: Map<String, JsonElement>) {
        cfg = cfg.copy(fileRevs = LinkedHashMap(fileRevs), badRevs = LinkedHashMap(badRevs), lastPullAt = lastPullAt, fullScanAt = fullScanAt, fileCounts = LinkedHashMap(fileCounts))
    }
    override suspend fun takePendingPurgeDev(): String? = pendingPurgeDev.also { pendingPurgeDev = null }
    override suspend fun setPendingPurgeDev(deviceId: String?) { pendingPurgeDev = deviceId }
}
