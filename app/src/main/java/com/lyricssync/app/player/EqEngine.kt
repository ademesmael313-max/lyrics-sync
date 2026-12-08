package com.lyricssync.app.player

import android.content.Context
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import com.lyricssync.app.storage.Prefs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The one owner of the audio effect chain (equalizer, bass boost, virtualizer).
 *
 * The UI edits a **10-band ISO curve** (31.5 Hz … 16 kHz) because that reads the
 * same on every phone. The device usually exposes fewer bands at its own centre
 * frequencies, so [applyBands] samples the curve at each device band with a
 * log-frequency interpolation. That way the screen is always the familiar
 * 10-band layout while the hardware still gets sane per-band gains.
 *
 * The chain is rebuilt whenever playback creates a new audio session, so the
 * curve, preamp and bass settings survive track changes even when the equalizer
 * screen is closed. Everything is persisted in [Prefs] after each edit.
 */
object EqEngine {

    /** The ten display bands, in Hz. */
    val BANDS = floatArrayOf(31.5f, 63f, 125f, 250f, 500f, 1_000f, 2_000f, 4_000f, 8_000f, 16_000f)
    val BAND_LABELS = arrayOf("31.5", "63", "125", "250", "500", "1 k", "2 k", "4 k", "8 k", "16 k")

    /** Range the sliders offer, in dB. */
    const val UI_MIN_DB = -12f
    const val UI_MAX_DB = 12f

    /** Built-in curves, applied verbatim to the ten display bands. */
    val PRESETS: List<Pair<String, FloatArray>> = listOf(
        "Flat" to FloatArray(10),
        "Bass" to floatArrayOf(7f, 6f, 4f, 2f, 0f, -1f, -1f, 0f, 1f, 2f),
        "Vocal" to floatArrayOf(-4f, -2f, 0f, 2f, 4f, 4f, 3f, 1f, 0f, 0f),
        "Rock" to floatArrayOf(5f, 4f, 2f, 0f, -1f, 0f, 2f, 3f, 4f, 4f),
        "Club" to floatArrayOf(4f, 4f, 2f, 0f, 0f, 1f, 2f, 3f, 3f, 2f),
        "Late night" to floatArrayOf(3f, 2f, 1f, 0f, -1f, -2f, -3f, -4f, -4f, -4f)
    )

    private var appContext: Context? = null
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null

    private var session = 0
    private var curve = FloatArray(10)
    private var preampDb = 0f
    private var eqEnabled = false
    private var mono = false
    private var bassAmount = 0
    private var surroundAmount = 0
    private var bypassed = false

    private var deviceCenters = FloatArray(0)
    private var deviceMinMb = -1200
    private var deviceMaxMb = 1200

    val isAvailable: Boolean get() = equalizer != null
    val enabled: Boolean get() = eqEnabled
    val isBypassed: Boolean get() = bypassed
    val preamp: Float get() = preampDb
    val bass: Int get() = bassAmount
    val surround: Int get() = surroundAmount
    val monoEnabled: Boolean get() = mono
    val deviceBandCount: Int get() = deviceCenters.size

    val curveCopy: FloatArray
        get() = curve.copyOf()

    /**
     * Extra level the bass/surround effects add on top of the curve, in dB.
     * BassBoost is a low shelf of up to ~9 dB at full strength and the
     * virtualizer widens with a couple of dB of gain, so a guard that only
     * looked at the curve said "safe" while the chain was already past 0 dB.
     */
    private val effectBoostDb: Float
        get() {
            if (!eqEnabled || bypassed) return 0f
            val bass = bassAmount / 1000f * 9f
            val widen = if (mono) 0f else surroundAmount / 1000f * 3f
            return bass + widen
        }

    /** Loudest point of the chain, in dB, so the UI can warn about clipping. */
    val peakDb: Float
        get() = curve.max() + preampDb + effectBoostDb

    private fun prefs(): Prefs? = appContext?.let { Prefs(it) }

    // ------------------------------------------------------------------ state

    fun load(context: Context) {
        appContext = context.applicationContext
        val store = Prefs(context)
        curve = store.eqCurve()
        preampDb = store.eqPreamp
        eqEnabled = store.eqEnabled
        mono = store.eqMono
        bassAmount = store.eqBass
        surroundAmount = store.eqSurround
    }

    /**
     * Opens the chain for [sessionId] (0 when nothing is playing). The curve is
     * loaded either way, so editing without a song still works and is applied
     * the moment playback starts.
     */
    fun open(context: Context, sessionId: Int): Boolean {
        load(context)
        bypassed = false
        if (sessionId <= 0) {
            releaseEffects()
            session = 0
            return false
        }
        if (sessionId != session || equalizer == null) {
            releaseEffects()
            session = sessionId
            if (!attach(sessionId)) return false
        }
        applyAll()
        return equalizer != null
    }

    /** Called by the player whenever a new MediaPlayer session exists. */
    fun onSession(context: Context, sessionId: Int) {
        load(context)
        if (sessionId <= 0) {
            releaseEffects()
            session = 0
            return
        }
        if (sessionId == session && equalizer != null) {
            applyAll()
            return
        }
        releaseEffects()
        session = sessionId
        if (eqEnabled) {
            if (attach(sessionId)) applyAll()
        }
    }

    /** Full teardown (the player owns the session, so this never stops audio). */
    fun release() {
        releaseEffects()
        session = 0
    }

    // ------------------------------------------------------------------- edits

    fun setBand(index: Int, db: Float) {
        if (index !in curve.indices) return
        curve[index] = db.coerceIn(UI_MIN_DB, UI_MAX_DB)
        prefs()?.saveEqCurve(curve)
        applyAll()
    }

    fun setCurve(values: FloatArray) {
        curve = FloatArray(BANDS.size) { index ->
            values.getOrElse(index) { 0f }.coerceIn(UI_MIN_DB, UI_MAX_DB)
        }
        prefs()?.saveEqCurve(curve)
        applyAll()
    }

    fun setEnabled(on: Boolean) {
        eqEnabled = on
        prefs()?.eqEnabled = on
        if (!on) {
            bypassed = false
        } else if (equalizer == null && session > 0) {
            attach(session)
        }
        applyAll()
    }

    fun setBypassed(on: Boolean) {
        bypassed = on
        applyAll()
    }

    fun setPreamp(db: Float) {
        preampDb = db.coerceIn(-12f, 6f)
        prefs()?.eqPreamp = preampDb
        applyAll()
    }

    fun setBass(amount: Int) {
        bassAmount = amount.coerceIn(0, 1000)
        prefs()?.eqBass = bassAmount
        trimHeadroomIfEnabled()
        applyAll()
    }

    fun setSurround(amount: Int) {
        surroundAmount = amount.coerceIn(0, 1000)
        prefs()?.eqSurround = surroundAmount
        trimHeadroomIfEnabled()
        applyAll()
    }

    /** Auto headroom has to follow the knobs too, not just the curve. */
    private fun trimHeadroomIfEnabled() {
        val store = prefs() ?: return
        if (!store.eqAutoHeadroom) return
        preampDb = autoHeadroomDb().coerceIn(-12f, 6f)
        store.eqPreamp = preampDb
    }

    /**
     * Mono is cosmetic on Android (there is no per-app downmix in MediaPlayer),
     * so it switches the virtualizer off and centres the image; the player
     * applies the centred balance itself.
     */
    fun setMono(on: Boolean) {
        mono = on
        prefs()?.eqMono = on
        applyAll()
    }

    /** Trims the preamp so the loudest point of the whole chain sits at 0 dB. */
    fun autoHeadroomDb(): Float = -max(0f, curve.max() + effectBoostDb)

    fun applyAutoHeadroom() {
        setPreamp(autoHeadroomDb())
    }

    fun presetCurve(name: String): FloatArray? {
        PRESETS.firstOrNull { it.first == name }?.let { return it.second.copyOf() }
        return prefs()?.eqPreset(name)
    }

    fun resetAll() {
        curve = FloatArray(BANDS.size)
        preampDb = 0f
        bassAmount = 0
        surroundAmount = 0
        mono = false
        prefs()?.apply {
            saveEqCurve(curve)
            eqPreamp = 0f
            eqBass = 0
            eqSurround = 0
            eqMono = false
        }
        applyAll()
    }

    // --------------------------------------------------------------- effects

    private fun attach(sessionId: Int): Boolean {
        val eq = runCatching { Equalizer(0, sessionId) }.getOrNull() ?: return false
        equalizer = eq
        runCatching { eq.enabled = false }
        val count = runCatching { eq.numberOfBands.toInt() }.getOrDefault(0)
        deviceCenters = FloatArray(count) { index ->
            runCatching { eq.getCenterFreq(index.toShort()) / 1000f }.getOrDefault(0f)
        }
        val range = runCatching { eq.bandLevelRange }.getOrDefault(shortArrayOf(-1500, 1500))
        deviceMinMb = range[0].toInt()
        deviceMaxMb = range[1].toInt()
        bassBoost = runCatching { BassBoost(0, sessionId) }.getOrNull()
        virtualizer = runCatching { Virtualizer(0, sessionId) }.getOrNull()
        return true
    }

    private fun applyAll() {
        applyBands()
        applyBass()
        applySurround()
    }

    private fun applyBands() {
        val eq = equalizer ?: return
        val active = eqEnabled && !bypassed
        runCatching { eq.enabled = active }
        val source = if (active) curve else FloatArray(BANDS.size)
        val shift = if (active) preampDb * 100f else 0f

        for (index in 0 until deviceCenters.size) {
            val centre = deviceCenters[index].takeIf { it > 0f }
                ?: BANDS[index % BANDS.size]
            val level = source.sampleAt(centre) * 100f + shift
            val clamped = level.roundToInt().coerceIn(deviceMinMb, deviceMaxMb)
            runCatching { eq.setBandLevel(index.toShort(), clamped.toShort()) }
        }
    }

    private fun applyBass() {
        val effect = bassBoost ?: return
        val supported = runCatching { effect.strengthSupported }.getOrDefault(false)
        val amount = if (eqEnabled && !bypassed) bassAmount else 0
        runCatching {
            if (supported) effect.setStrength(amount.toShort())
            effect.enabled = supported && amount > 0
        }
    }

    private fun applySurround() {
        val effect = virtualizer ?: return
        val supported = runCatching { effect.strengthSupported }.getOrDefault(false)
        val amount = if (eqEnabled && !bypassed && !mono) surroundAmount else 0
        runCatching {
            if (supported) effect.setStrength(amount.toShort())
            effect.enabled = supported && amount > 0
        }
    }

    private fun releaseEffects() {
        equalizer?.let { effect ->
            runCatching { effect.enabled = false }
            runCatching { effect.release() }
        }
        bassBoost?.let { effect ->
            runCatching { effect.enabled = false }
            runCatching { effect.release() }
        }
        virtualizer?.let { effect ->
            runCatching { effect.enabled = false }
            runCatching { effect.release() }
        }
        equalizer = null
        bassBoost = null
        virtualizer = null
        deviceCenters = FloatArray(0)
    }

    /** Log-frequency interpolation between the ten display bands. */
    private fun FloatArray.sampleAt(hz: Float): Float {
        if (isEmpty()) return 0f
        if (hz <= BANDS.first()) return first()
        if (hz >= BANDS.last()) return last()
        for (index in 0 until BANDS.size - 1) {
            if (hz <= BANDS[index + 1]) {
                val low = log10(BANDS[index])
                val high = log10(BANDS[index + 1])
                val t = ((log10(hz) - low) / (high - low)).coerceIn(0f, 1f)
                return this[index] + (this[index + 1] - this[index]) * t
            }
        }
        return last()
    }
}
