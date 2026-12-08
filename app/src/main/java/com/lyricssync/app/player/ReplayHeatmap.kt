package com.lyricssync.app.player

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Per-song "most replayed" heatmap.
 *
 * Each song is split into [BUCKETS] normalised time buckets (0 %–100 %). While a
 * song plays, the bucket under the playhead is incremented once per
 * [TICK_MS]; when the user rewinds or seeks backwards into a segment it is
 * incremented again, which is what makes a chorus out-rank the rest.
 *
 * Storage is one JSON blob in `SharedPreferences` rather than Room: the app is
 * dependency-free (no Room/annotation processor available here), the data is
 * tiny (100 ints per song), and the whole map is read once per track instead of
 * queried per pixel. The shape is deliberately Room-shaped (`song_id`, bucket
 * index, hits) so it can be migrated to a real table later without touching the
 * UI.
 */
class ReplayHeatmap(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("replay_heatmap", Context.MODE_PRIVATE)

    /** Cached, in-memory map for the song currently on screen. */
    private var cachedUri: String? = null
    private var cached: IntArray = IntArray(BUCKETS)

    /** Hits for [uri], always [BUCKETS] long. */
    fun buckets(uri: String): IntArray {
        if (uri == cachedUri) return cached
        val loaded = runCatching {
            val raw = prefs.getString(key(uri), null) ?: return@runCatching IntArray(BUCKETS)
            val array = JSONArray(raw)
            val out = IntArray(BUCKETS)
            for (index in 0 until minOf(BUCKETS, array.length())) {
                out[index] = array.optInt(index, 0)
            }
            out
        }.getOrDefault(IntArray(BUCKETS))
        cachedUri = uri
        cached = loaded
        return loaded
    }

    /** Records one listen tick at [positionMs]. */
    fun noteListen(uri: String, positionMs: Long, durationMs: Long) {
        if (uri.isBlank() || durationMs <= 0L) return
        add(uri, bucketFor(positionMs, durationMs), 1)
    }

    /** Records a deliberate rewind into [positionMs] (counts double). */
    fun noteRewind(uri: String, positionMs: Long, durationMs: Long) {
        if (uri.isBlank() || durationMs <= 0L) return
        add(uri, bucketFor(positionMs, durationMs), 2)
    }

    private fun add(uri: String, bucket: Int, amount: Int) {
        if (bucket !in 0 until BUCKETS) return
        val current = buckets(uri).copyOf()
        current[bucket] = current[bucket] + amount
        cachedUri = uri
        cached = current
        persist(uri, current)
    }

    fun bucketFor(positionMs: Long, durationMs: Long): Int {
        if (durationMs <= 0L) return 0
        val fraction = (positionMs.toDouble() / durationMs).coerceIn(0.0, 0.9999)
        return (fraction * BUCKETS).toInt().coerceIn(0, BUCKETS - 1)
    }

    /** Time of a bucket's centre, used by "tap the climax to jump there". */
    fun timeFor(bucket: Int, durationMs: Long): Long =
        ((bucket + 0.5f) / BUCKETS * durationMs).toLong()

    /** Index of the hottest bucket, or -1 when the song has no history. */
    fun climaxBucket(uri: String): Int {
        val data = buckets(uri)
        var best = -1
        var bestValue = 0
        for (index in data.indices) {
            if (data[index] > bestValue) {
                bestValue = data[index]
                best = index
            }
        }
        return if (bestValue <= 0) -1 else best
    }

    /** Highest hit count, for the canvas to normalise against. */
    fun peak(uri: String): Int = buckets(uri).maxOrNull() ?: 0

    /**
     * Keeps the stream honest: old entries are pruned once the store grows past
     * [MAX_SONGS], so a shared-device library cannot bloat the prefs file.
     */
    private fun persist(uri: String, data: IntArray) {
        runCatching {
            val array = JSONArray()
            data.forEach { array.put(it) }
            val editor = prefs.edit().putString(key(uri), array.toString())
            val all = prefs.all.keys
            if (all.size > MAX_SONGS) {
                // Drop the lexicographically first entries; the exact eviction
                // policy matters less than a bounded file.
                all.sorted().take(all.size - MAX_SONGS).forEach { editor.remove(it) }
            }
            editor.apply()
        }
    }

    private fun key(uri: String): String = "song:" + uri.hashCode().toUInt().toString(16)

    companion object {
        /** 100 buckets = 1 % of the song each, as specified. */
        const val BUCKETS = 100

        /** One listen tick per second of playback. */
        const val TICK_MS = 1000L

        const val MAX_SONGS = 400
    }
}

/**
 * Decides *when* to write a hit, separate from the storage so the logic is
 * testable: one hit per bucket per second of forward playback, and an extra hit
 * whenever the playhead jumps backwards into a bucket.
 */
class ReplayRecorder(private val store: ReplayHeatmap) {

    private var uri: String? = null
    private var durationMs = 0L
    private var lastBucket = -1
    private var lastTickMs = 0L

    fun onTrack(uri: String?, durationMs: Long) {
        this.uri = uri
        this.durationMs = durationMs
        lastBucket = -1
        lastTickMs = 0L
    }

    /** Call on every progress tick. */
    fun onPosition(positionMs: Long, nowMs: Long) {
        val song = uri ?: return
        if (durationMs <= 0L) return
        val bucket = store.bucketFor(positionMs, durationMs)
        val backwards = lastBucket >= 0 && bucket < lastBucket - 1
        if (backwards) {
            // A rewind: the segment the user went back to is worth double.
            store.noteRewind(song, positionMs, durationMs)
            lastTickMs = nowMs
            lastBucket = bucket
            return
        }
        // One hit per second of forward playback, whatever the tick rate is.
        if (lastTickMs == 0L || bucket != lastBucket || nowMs - lastTickMs >= ReplayHeatmap.TICK_MS) {
            store.noteListen(song, positionMs, durationMs)
            lastTickMs = nowMs
        }
        lastBucket = bucket
    }
}
