package com.lyricssync.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.lyricssync.app.player.EqEngine
import com.lyricssync.app.player.PlayerController
import com.lyricssync.app.storage.Prefs
import com.lyricssync.app.ui.EqBandSlider
import com.lyricssync.app.ui.EqCurveView
import com.lyricssync.app.ui.EqKnob
import com.lyricssync.app.ui.Motion
import com.lyricssync.app.ui.Theme
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Full-screen equalizer in the style of the reference player: a device card
 * with the on/off switch, preset pills and ten tall band sliders on the Bands
 * page, and bass / surround / preamp / volume / balance on the Room page.
 *
 * Things it does beyond a list of sliders:
 *  - the ten ISO bands are interpolated onto whatever bands the phone exposes,
 *    so the screen is identical on every device;
 *  - custom curves are saved as named presets (long-press a saved pill to
 *    delete it);
 *  - A/B instantly bypasses the whole chain to compare against flat;
 *  - Auto headroom trims the preamp so a boosted curve cannot clip;
 *  - the curve, preamp, bass and balance persist and are re-applied to every
 *    new audio session.
 */
class EqualizerActivity : Activity(), PlayerController.Listener {

    private lateinit var player: PlayerController
    private lateinit var prefs: Prefs
    private lateinit var colors: Theme.Colors

    private lateinit var bandsPage: View
    private lateinit var roomPage: View
    private lateinit var tabBands: TextView
    private lateinit var tabRoom: TextView

    private lateinit var bandsRow: LinearLayout
    private lateinit var curveView: EqCurveView
    private lateinit var presetsRow: LinearLayout
    private lateinit var deviceName: TextView
    private lateinit var enableSwitch: Switch
    private lateinit var clipBadge: TextView
    private lateinit var compareButton: TextView
    private lateinit var hint: TextView

    private lateinit var bassKnob: EqKnob
    private lateinit var bassValue: TextView
    private lateinit var surroundKnob: EqKnob
    private lateinit var surroundValue: TextView
    private lateinit var preampBar: SeekBar
    private lateinit var preampValue: TextView
    private lateinit var preampSegments: LinearLayout
    private lateinit var volumeBar: SeekBar
    private lateinit var volumeValue: TextView
    private lateinit var balanceKnob: EqKnob
    private lateinit var balanceValue: TextView
    private lateinit var stereoMono: LinearLayout
    private lateinit var headroomSwitch: Switch

    private val bandSliders = ArrayList<EqBandSlider>()
    private val bandGains = ArrayList<TextView>()

    /** Guards listener callbacks while the UI is being written from the engine. */
    private var syncing = false

    /** Which page the Bands/Room switch is showing, for the slide direction. */
    private var pageIndex = 0

    /**
     * True while the Room knobs are sweeping to their saved positions. The sweep
     * is cosmetic — without this the engine would be fed every intermediate value
     * and the bass would audibly wobble on the way to where it already was.
     */
    private var roomSweeping = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        player = PlayerController.get(this)
        prefs = Prefs(this)
        colors = Theme.colors(this)
        EqEngine.load(this)
        player.addListener(this)
        setContentView(buildRoot())
        Theme.apply(this)
        Theme.watch(this)
        bindSession()
        Theme.enter(this, findViewById(android.R.id.content), riseDp = 6f)
        // The towers rise to the saved curve once, so the screen assembles
        // itself instead of appearing fully drawn.
        findViewById<View>(android.R.id.content).post {
            animateBands(List(EqEngine.BANDS.size) { 0f })
            curveView.setGains(EqEngine.curveCopy, animate = true, durationMs = 720L)
        }
    }

    override fun onDestroy() {
        player.removeListener(this)
        super.onDestroy()
    }

    // ------------------------------------------------------------------- build

    private fun buildRoot(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }
        root.addView(header())
        val pages = FrameLayout(this)
        bandsPage = buildBandsPage()
        roomPage = buildRoomPage()
        pages.addView(
            bandsPage,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        pages.addView(
            roomPage,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        root.addView(pages, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(tabBar())
        roomPage.visibility = View.GONE
        showPage(0)
        return root
    }

    private fun header(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(4))
        }
        bar.addView(iconButton(R.drawable.ic_back, "Back") { finish() })

        bar.addView(
            label("Equalizer", 21f, colors.textPrimary).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(dp(10), 0, 0, 0)
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        compareButton = label("A/B", 12f, colors.textSecondary).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = Theme.rounded(colors.surfaceAlt, dp(999).toFloat(), colors.divider)
            contentDescription = "Compare the curve with flat"
            setOnClickListener { toggleCompare() }
        }
        bar.addView(compareButton)
        bar.addView(iconButton(R.drawable.ic_more, "More options") { showOverflow(it) })
        return bar
    }

    // -------------------------------------------------------------- bands page

    private fun buildBandsPage(): View {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(2), dp(14), dp(6))
        }
        page.addView(deviceCard())
        page.addView(
            presetStrip(),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        )

        clipBadge = label("", 11f, colors.accent).apply {
            visibility = View.GONE
            setPadding(dp(2), dp(8), dp(2), 0)
        }
        page.addView(clipBadge)

        // The curve above the towers: it draws whatever the towers are showing,
        // recolours with the shape of the band curve, and carries a travelling
        // dot on the loudest band.
        curveView = EqCurveView(this).apply {
            minDb = EqEngine.UI_MIN_DB
            maxDb = EqEngine.UI_MAX_DB
            accentColor = colors.accent
            lineColor = colors.textPrimary
            gridColor = Theme.withAlpha(colors.textPrimary, 0x1E)
            setGains(EqEngine.curveCopy, animate = false)
        }
        page.addView(
            curveView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(54)
            ).apply { topMargin = dp(4) }
        )

        bandsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buildBandTowers()
        page.addView(
            bandsRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply { topMargin = dp(6) }
        )

        hint = label("", 11f, colors.textSecondary).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        }
        page.addView(hint)
        return page
    }

    private fun deviceCard(): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Theme.rounded(colors.surface, dp(16).toFloat(), colors.divider)
            setPadding(dp(14), dp(6), dp(6), dp(6))
        }
        card.addView(
            ImageView(this).apply {
                setImageResource(R.drawable.ic_volume)
                setColorFilter(colors.accent)
            },
            LinearLayout.LayoutParams(dp(20), dp(20))
        )
        deviceName = label(outputName(), 15f, colors.accent).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(12), dp(10), dp(8), dp(10))
        }
        card.addView(deviceName, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val switchStates = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        enableSwitch = Switch(this).apply {
            isChecked = EqEngine.enabled
            thumbTintList = ColorStateList(
                switchStates,
                intArrayOf(colors.accent, colors.textSecondary)
            )
            trackTintList = ColorStateList(
                switchStates,
                intArrayOf(Theme.withAlpha(colors.accent, 0x66), colors.surfaceAlt)
            )
            contentDescription = "Equalizer enabled"
            setOnCheckedChangeListener { _, checked -> setChainEnabled(checked) }
        }
        card.addView(enableSwitch)
        return card
    }

    private fun presetStrip(): View {
        presetsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buildChips()
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(presetsRow)
        }
    }

    private fun buildChips() {
        if (!::presetsRow.isInitialized) return
        presetsRow.removeAllViews()
        val current = EqEngine.curveCopy

        EqEngine.PRESETS.forEach { (name, curve) ->
            presetsRow.addView(chip(name, current.contentEquals(curve)) {
                applyPreset(curve)
            }.apply { tag = curve })
        }
        prefs.eqPresetNames().forEach { name ->
            val curve = prefs.eqPreset(name) ?: return@forEach
            presetsRow.addView(chip(name, current.contentEquals(curve)) {
                applyPreset(curve)
            }.apply {
                tag = curve
                setOnLongClickListener {
                    confirmDeletePreset(name)
                    true
                }
            })
        }
        presetsRow.addView(chip("+ Save", false) { promptSavePreset() })
    }

    private fun chip(labelText: String, selected: Boolean, onClick: () -> Unit): TextView =
        label(labelText, 13f, colors.textSecondary).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(9), dp(16), dp(9))
            setOnClickListener { view ->
                Motion.pop(view, 1.06f)
                onClick()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(8) }
            paintChip(this, selected)
        }

    private fun paintChip(view: TextView, selected: Boolean) {
        view.setTextColor(if (selected) colors.accent else colors.textSecondary)
        view.background = Theme.rounded(
            if (selected) colors.accentDim else Color.TRANSPARENT,
            dp(999).toFloat(),
            if (selected) colors.accent else colors.divider
        )
    }

    /** Repaints just the preset highlights as the curve moves. */
    private fun refreshPresetSelection() {
        if (!::presetsRow.isInitialized) return
        val current = EqEngine.curveCopy
        for (index in 0 until presetsRow.childCount) {
            val view = presetsRow.getChildAt(index) as? TextView ?: continue
            val curve = view.tag as? FloatArray ?: continue
            paintChip(view, current.contentEquals(curve))
        }
    }

    private fun buildBandTowers() {
        bandsRow.removeAllViews()
        bandSliders.clear()
        bandGains.clear()
        EqEngine.BAND_LABELS.indices.forEach { index ->
            val column = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            val frequency = label(EqEngine.BAND_LABELS[index], 11f, colors.textSecondary).apply {
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            column.addView(frequency, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))

            val gain = label("0.0", 11f, colors.textSecondary).apply {
                gravity = Gravity.CENTER
                typeface = Typeface.MONOSPACE
                setPadding(0, dp(2), 0, 0)
            }
            column.addView(gain, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))

            val slider = EqBandSlider(this).apply {
                label = EqEngine.BAND_LABELS[index]
                minDb = EqEngine.UI_MIN_DB
                maxDb = EqEngine.UI_MAX_DB
                valueDb = EqEngine.curveCopy[index]
                accentColor = colors.accent
                trackColor = Theme.withAlpha(colors.textPrimary, 0x30)
                thumbColor = colors.textPrimary
                onValueChanged = { db -> onBandChanged(index, db) }
            }
            column.addView(
                slider,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                ).apply { topMargin = dp(8) }
            )

            bandSliders.add(slider)
            bandGains.add(gain)
            bandsRow.addView(
                column,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            )
        }
    }

    private fun onBandChanged(index: Int, db: Float) {
        // The graph tracks the finger exactly while dragging; the engine call
        // below is what actually changes the sound.
        curveView.snapTo(FloatArray(bandSliders.size) { bandSliders[it].valueDb })
        val gain = bandGains.getOrNull(index)
        gain?.text = formatDb(db)
        gain?.setTextColor(if (db == 0f) colors.textSecondary else colors.accent)
        if (syncing) return
        if (EqEngine.isBypassed) EqEngine.setBypassed(false)
        EqEngine.setBand(index, db)
        if (prefs.eqAutoHeadroom) {
            EqEngine.applyAutoHeadroom()
            refreshPreampUi()
        }
        refreshClip()
        refreshPresetSelection()
    }

    private fun applyPreset(curve: FloatArray) {
        if (!EqEngine.enabled) {
            enableSwitch.isChecked = true
        }
        exitBypass()
        // Remember where the thumbs are so the new curve is eased in from there.
        val before = bandSliders.map { it.valueDb }
        EqEngine.setCurve(curve)
        if (prefs.eqAutoHeadroom) EqEngine.applyAutoHeadroom()
        syncCurveUi()
        animateBands(before)
        // The same sweep, drawn: the curve eases across rather than jumping.
        curveView.setGains(EqEngine.curveCopy, animate = true, durationMs = 460L)
        buildChips()
    }

    /**
     * Eases each band from [from] to the engine's current curve, staggered from
     * left to right so a preset change reads as a sweep across the spectrum.
     */
    private fun animateBands(from: List<Float>) {
        val curve = EqEngine.curveCopy
        bandSliders.forEachIndexed { index, slider ->
            val target = curve.getOrElse(index) { 0f }
            val start = from.getOrElse(index) { 0f }
            if (start == target) {
                slider.valueDb = target
                return@forEachIndexed
            }
            Motion.countTo(start, target, 320L + index * 24L, startDelayMs = index * 26L) { value ->
                slider.valueDb = value
            }
        }
    }

    // --------------------------------------------------------------- room page

    private fun buildRoomPage(): View {
        val scroll = ScrollView(this).apply { clipToPadding = false }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(2), dp(20), dp(26))
        }

        bassKnob = EqKnob(this).apply {
            label = "Bass boost"
            accentColor = colors.accent
            trackColor = Theme.withAlpha(colors.textPrimary, 0x30)
            faceColor = colors.surface
            value = EqEngine.bass / 1000f
        }
        bassValue = label("${(bassKnob.value * 100).roundToInt()}%", 13f, colors.textPrimary)
        bassKnob.onValueChanged = { value ->
            bassValue.text = "${(value * 100).roundToInt()}%"
            if (!syncing && !roomSweeping) {
                EqEngine.setBass((value * 1000).roundToInt())
                if (!EqEngine.enabled) enableSwitch.isChecked = true
                // Bass adds level, so the headroom trim and the clip warning move with it.
                if (prefs.eqAutoHeadroom) refreshPreampUi()
                refreshClip()
            }
        }

        surroundKnob = EqKnob(this).apply {
            label = "Surround Sound"
            accentColor = colors.accent
            trackColor = Theme.withAlpha(colors.textPrimary, 0x30)
            faceColor = colors.surface
            value = EqEngine.surround / 1000f
        }
        surroundValue = label("${(surroundKnob.value * 100).roundToInt()}%", 13f, colors.textPrimary)
        surroundKnob.onValueChanged = { value ->
            surroundValue.text = "${(value * 100).roundToInt()}%"
            if (!syncing && !roomSweeping) {
                EqEngine.setSurround((value * 1000).roundToInt())
                if (!EqEngine.enabled) enableSwitch.isChecked = true
                if (prefs.eqAutoHeadroom) refreshPreampUi()
                refreshClip()
            }
        }

        val knobs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, dp(10))
        }
        knobs.addView(
            knobColumn("Bass boost", bassKnob, bassValue),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        knobs.addView(
            knobColumn("Surround Sound", surroundKnob, surroundValue),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        page.addView(knobs)
        page.addView(divider())

        page.addView(sectionLabel("Preamp"))
        preampSegments = segmented(listOf("Headroom\n\u22126 dB", "Off\n0 dB", "Boost\n+2 dB")) { index ->
            headroomSwitch.isChecked = false
            prefs.eqAutoHeadroom = false
            EqEngine.setPreamp(when (index) {
                0 -> -6f
                2 -> 2f
                else -> 0f
            })
            refreshPreampUi()
            refreshClip()
        }
        page.addView(preampSegments)
        preampValue = label("", 12f, colors.textPrimary).apply {
            gravity = Gravity.END
            setPadding(0, dp(6), dp(2), 0)
        }
        page.addView(preampValue)
        preampBar = tintedSeekBar(-12f, 6f)
        preampBar.setOnSeekBarChangeListener(simpleListener { value ->
            val db = -12f + value / 10f
            EqEngine.setPreamp(db)
            preampValue.text = "${formatDb(db)} dB"
            refreshSegments(preampSegments, nearestSegment(db))
            refreshClip()
        })
        page.addView(preampBar)
        page.addView(divider())

        page.addView(sectionLabel("Volume"))
        volumeValue = label("", 12f, colors.textPrimary).apply {
            gravity = Gravity.END
            setPadding(0, dp(6), dp(2), 0)
        }
        page.addView(volumeValue)
        volumeBar = SeekBar(this).apply {
            max = 100
            progress = (prefs.volume * 100).roundToInt().coerceIn(0, 100)
            progressTintList = ColorStateList.valueOf(colors.accent)
            thumbTintList = ColorStateList.valueOf(colors.accent)
            progressBackgroundTintList = ColorStateList.valueOf(Theme.withAlpha(colors.textPrimary, 0x30))
            contentDescription = "Player volume"
        }
        volumeBar.setOnSeekBarChangeListener(simpleListener { value ->
            val level = value / 100f
            prefs.volume = level
            player.setVolume(level)
            volumeValue.text = "$value%"
        })
        page.addView(volumeBar)
        page.addView(divider())

        balanceKnob = EqKnob(this).apply {
            label = "Audio channel balance"
            accentColor = colors.accent
            trackColor = Theme.withAlpha(colors.textPrimary, 0x30)
            faceColor = colors.surface
            value = (prefs.eqBalance + 1f) / 2f
        }
        balanceValue = label(balanceLabel(balanceKnob.value), 12f, colors.textSecondary).apply {
            gravity = Gravity.CENTER
        }
        balanceKnob.onValueChanged = { value ->
            balanceValue.text = balanceLabel(value)
            if (!syncing && !roomSweeping) {
                val pan = (value - 0.5f) * 2f
                prefs.eqBalance = pan
                player.setBalance(pan)
            }
        }

        stereoMono = segmented(listOf("Stereo", "Mono")) { index ->
            val mono = index == 1
            EqEngine.setMono(mono)
            if (mono) {
                prefs.eqBalance = 0f
                player.setBalance(0f)
                syncing = true
                balanceKnob.value = 0.5f
                syncing = false
                balanceValue.text = balanceLabel(0.5f)
            }
            refreshSegments(stereoMono, if (mono) 1 else 0)
        }

        val channelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        val channelLeft = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(stereoMono, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            addView(label("Mono centres the image and switches off widening.", 10f, colors.textSecondary).apply {
                setPadding(dp(2), dp(8), 0, 0)
            })
        }
        channelRow.addView(channelLeft, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        channelRow.addView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(balanceKnob, LinearLayout.LayoutParams(dp(112), dp(112)))
                addView(balanceValue)
            },
            LinearLayout.LayoutParams(dp(150), LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        page.addView(channelRow)
        page.addView(divider())

        headroomSwitch = Switch(this).apply {
            isChecked = prefs.eqAutoHeadroom
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(colors.accent, colors.textSecondary)
            )
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(Theme.withAlpha(colors.accent, 0x66), colors.surfaceAlt)
            )
            setOnCheckedChangeListener { _, checked ->
                if (syncing) return@setOnCheckedChangeListener
                prefs.eqAutoHeadroom = checked
                if (checked) EqEngine.applyAutoHeadroom()
                preampBar.isEnabled = !checked
                refreshPreampUi()
                refreshClip()
                if (checked) {
                    Toast.makeText(
                        this@EqualizerActivity,
                        "Preamp trimmed to ${formatDb(EqEngine.preamp)} dB",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
        val headroomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(4))
        }
        headroomRow.addView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(label("Auto headroom", 15f, colors.textPrimary))
                addView(label("Lowers the preamp so boosted bands never clip", 11f, colors.textSecondary).apply {
                    setPadding(0, dp(2), 0, 0)
                })
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        headroomRow.addView(headroomSwitch)
        page.addView(headroomRow)

        page.addView(label(
            "Bass and surround use the phone's own effects. If a phone lacks them the " +
                "control stays saved for the next device.",
            10.5f,
            colors.textSecondary
        ).apply { setPadding(0, dp(12), 0, 0) })

        scroll.addView(page)
        return scroll
    }

    private fun knobColumn(title: String, knob: EqKnob, value: TextView): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(knob, LinearLayout.LayoutParams(dp(132), dp(132)))
            addView(label(title, 14f, colors.textSecondary).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, dp(2))
            })
            addView(value.apply { gravity = Gravity.CENTER })
        }

    // ---------------------------------------------------------------- wiring

    private fun bindSession() {
        val session = player.audioSessionId
        val available = EqEngine.open(this, session)
        player.setVolume(prefs.volume)
        player.setBalance(prefs.eqBalance)
        resetCompareButton()

        syncing = true
        enableSwitch.isChecked = EqEngine.enabled
        syncing = false

        syncCurveUi()
        syncRoomUi()
        buildChips()

        hint.text = when {
            available -> "Live on this song \u00b7 mapped to ${EqEngine.deviceBandCount} device bands"
            session == 0 ->
                "Start a song to hear the curve \u2014 it is saved and applied on play"
            else -> "This phone does not expose equalizer effects; your curve is still saved"
        }
    }

    private fun setChainEnabled(on: Boolean) {
        if (syncing) return
        EqEngine.setEnabled(on)
        if (on && player.audioSessionId == 0) {
            Toast.makeText(
                this,
                "Curve saved \u2014 it switches on as soon as a song plays",
                Toast.LENGTH_SHORT
            ).show()
        }
        refreshClip()
    }

    private fun exitBypass() {
        if (!EqEngine.isBypassed) return
        EqEngine.setBypassed(false)
        resetCompareButton()
    }

    private fun resetCompareButton() {
        compareButton.text = "A/B"
        compareButton.setTextColor(colors.textSecondary)
        compareButton.background = Theme.rounded(
            colors.surfaceAlt,
            dp(999).toFloat(),
            colors.divider
        )
    }

    private fun toggleCompare() {
        if (!EqEngine.enabled) {
            // Comparing against flat only means something once the chain is on.
            enableSwitch.isChecked = true
        }
        val bypassed = !EqEngine.isBypassed
        EqEngine.setBypassed(bypassed)
        compareButton.text = if (bypassed) "B" else "A/B"
        compareButton.setTextColor(if (bypassed) colors.background else colors.textSecondary)
        compareButton.background = if (bypassed) {
            Theme.rounded(colors.accent, dp(999).toFloat())
        } else {
            Theme.rounded(colors.surfaceAlt, dp(999).toFloat(), colors.divider)
        }
        Toast.makeText(
            this,
            if (bypassed) "B \u2014 flat, for comparison" else "A \u2014 your curve",
            Toast.LENGTH_SHORT
        ).show()
        refreshClip()
    }

    private fun syncCurveUi() {
        val curve = EqEngine.curveCopy
        syncing = true
        bandSliders.forEachIndexed { index, slider ->
            val db = curve.getOrElse(index) { 0f }
            slider.valueDb = db
            bandGains[index].text = formatDb(db)
            bandGains[index].setTextColor(if (db == 0f) colors.textSecondary else colors.accent)
        }
        preampBar.progress = ((EqEngine.preamp + 12f) * 10).roundToInt().coerceIn(0, 180)
        preampValue.text = "${formatDb(EqEngine.preamp)} dB"
        preampBar.isEnabled = !prefs.eqAutoHeadroom
        refreshSegments(preampSegments, nearestSegment(EqEngine.preamp))
        syncing = false
        refreshClip()
    }

    /**
     * @param sweep turn the knobs to their saved positions instead of snapping,
     * used when the Room page is opened so the scale settles in front of you.
     */
    private fun syncRoomUi(sweep: Boolean = false) {
        syncing = true
        headroomSwitch.isChecked = prefs.eqAutoHeadroom
        val bass = EqEngine.bass / 1000f
        val surround = EqEngine.surround / 1000f
        val balance = (prefs.eqBalance + 1f) / 2f
        if (sweep) {
            // Slight stagger so the three knobs do not move as one rigid block.
            roomSweeping = true
            bassKnob.sweepTo(bass, 520L, 40L)
            surroundKnob.sweepTo(surround, 520L, 130L)
            balanceKnob.sweepTo(balance, 520L, 220L)
            // 220 ms delay + 520 ms sweep, rounded up.
            bassKnob.postDelayed({ roomSweeping = false }, 820L)
        } else {
            bassKnob.value = bass
            surroundKnob.value = surround
            balanceKnob.value = balance
        }
        bassValue.text = "${(EqEngine.bass / 10f).roundToInt()}%"
        surroundValue.text = "${(EqEngine.surround / 10f).roundToInt()}%"
        balanceValue.text = balanceLabel(balanceKnob.value)
        refreshSegments(stereoMono, if (EqEngine.monoEnabled) 1 else 0)
        volumeBar.progress = (prefs.volume * 100).roundToInt().coerceIn(0, 100)
        volumeValue.text = "${volumeBar.progress}%"
        syncing = false
    }

    private fun refreshPreampUi() {
        syncing = true
        preampBar.progress = ((EqEngine.preamp + 12f) * 10).roundToInt().coerceIn(0, 180)
        preampValue.text = "${formatDb(EqEngine.preamp)} dB"
        preampBar.isEnabled = !prefs.eqAutoHeadroom
        refreshSegments(preampSegments, nearestSegment(EqEngine.preamp))
        syncing = false
    }

    private fun refreshClip() {
        val peak = EqEngine.peakDb
        val clipping = EqEngine.enabled && !EqEngine.isBypassed && peak > 0.4f
        if (clipping) {
            clipBadge.text = "Peak ${formatDb(peak)} dB \u00b7 turn on Auto headroom or lower the preamp"
        }
        Motion.fade(clipBadge, clipping)
    }

    /** Cross-fades the two pages, sliding in from the side the user came from. */
    private fun showPage(index: Int) {
        if (!::bandsPage.isInitialized) return
        val next = if (index == 0) bandsPage else roomPage
        val previous = if (index == 0) roomPage else bandsPage
        paintTab(tabBands, index == 0)
        paintTab(tabRoom, index == 1)
        if (index == pageIndex) {
            next.visibility = View.VISIBLE
            return
        }
        val density = resources.displayMetrics.density
        val direction = if (index > pageIndex) 1f else -1f
        pageIndex = index
        previous.animate().cancel()
        previous.animate()
            .alpha(0f)
            .translationX(-26f * density * direction)
            .setDuration(130L)
            .withEndAction {
                previous.visibility = View.GONE
                previous.alpha = 1f
                previous.translationX = 0f
            }
            .start()
        next.animate().cancel()
        next.visibility = View.VISIBLE
        next.alpha = 0f
        next.translationX = 26f * density * direction
        Motion.slideIn(next, 26f * density * direction, durationMs = 240L)
        // Entering Room sweeps the knobs to their saved positions; entering Bands
        // redraws the curve so the page arrives with the graph already moving.
        if (index == 1) {
            next.post { syncRoomUi(sweep = true) }
        } else {
            curveView.post { curveView.setGains(EqEngine.curveCopy, animate = true, durationMs = 420L) }
        }
    }

    private fun paintTab(tab: TextView, selected: Boolean) {
        val colour = if (selected) colors.accent else colors.textSecondary
        tab.setTextColor(colour)
        tab.background = if (selected) {
            Theme.rounded(colors.accentDim, dp(16).toFloat())
        } else {
            null
        }
        runCatching { tab.setCompoundDrawableTintList(ColorStateList.valueOf(colour)) }
    }

    private fun tabBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = Theme.rounded(colors.surface, 0f)
            setPadding(0, dp(4), 0, dp(6))
        }
        tabBands = tabView("Bands", R.drawable.ic_equalizer) { showPage(0) }
        tabRoom = tabView("Room", R.drawable.ic_settings) { showPage(1) }
        bar.addView(tabBands, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(tabRoom, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return bar
    }

    private fun tabView(labelText: String, iconRes: Int, onClick: () -> Unit): TextView =
        label(labelText, 12f, colors.textSecondary).apply {
            text = labelText
            gravity = Gravity.CENTER
            setPadding(0, dp(9), 0, dp(5))
            setCompoundDrawablesWithIntrinsicBounds(0, iconRes, 0, 0)
            compoundDrawablePadding = dp(4)
            setOnClickListener { onClick() }
            Theme.pressable(this, 0.94f)
        }

    // --------------------------------------------------------------- presets

    private fun promptSavePreset() {
        val input = EditText(this).apply {
            hint = "Preset name"
            background = Theme.rounded(colors.surfaceAlt, dp(14).toFloat(), colors.divider)
            setPadding(dp(18), dp(14), dp(18), dp(14))
            setTextColor(colors.textPrimary)
            setHintTextColor(colors.textSecondary)
        }
        AlertDialog.Builder(this)
            .setTitle("Save curve as preset")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                prefs.saveEqPreset(name, EqEngine.curveCopy)
                buildChips()
                Toast.makeText(this, "Saved \u201c$name\u201d", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun confirmDeletePreset(name: String) {
        AlertDialog.Builder(this)
            .setTitle("Delete \u201c$name\u201d?")
            .setMessage("The saved curve is removed; the bands stay as they are now.")
            .setNegativeButton("Keep", null)
            .setPositiveButton("Delete") { _, _ ->
                prefs.deleteEqPreset(name)
                buildChips()
            }
            .show()
    }

    private fun showOverflow(anchor: View) {
        val menu = PopupMenu(this, anchor)
        menu.menu.add(0, 1, 0, "Save curve as preset")
        menu.menu.add(0, 2, 1, "Reset all effects")
        menu.menu.add(0, 3, 2, "About the equalizer")
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> promptSavePreset()
                2 -> resetAll()
                else -> showAbout()
            }
            true
        }
        menu.show()
    }

    private fun resetAll() {
        exitBypass()
        EqEngine.resetAll()
        prefs.eqBalance = 0f
        player.setBalance(0f)
        syncing = true
        enableSwitch.isChecked = EqEngine.enabled
        syncing = false
        syncCurveUi()
        syncRoomUi()
        buildChips()
        Toast.makeText(this, "Equalizer reset", Toast.LENGTH_SHORT).show()
    }

    private fun showAbout() {
        AlertDialog.Builder(this)
            .setTitle("About this equalizer")
            .setMessage(
                "Ten ISO bands (31.5 Hz to 16 kHz) are mapped onto the bands your phone " +
                    "actually exposes, so the curve behaves the same on every device.\n\n" +
                    "A/B (top right) instantly bypasses the whole chain to compare with flat.\n\n" +
                    "Auto headroom trims the preamp by the largest boost so a bass-heavy " +
                    "curve does not clip.\n\n" +
                    "Custom presets are saved on this phone; long-press one to delete it."
            )
            .setPositiveButton("Got it", null)
            .show()
    }

    // --------------------------------------------------------------- helpers

    override fun onAudioSession(sessionId: Int) {
        runOnUiThread { bindSession() }
    }

    private fun outputName(): String {
        val manager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return "This device"
        val devices = runCatching { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }
            .getOrNull() ?: return "This device"
        val types = devices.map { it.type }
        return when {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP in types -> "Bluetooth headphones"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO in types -> "Bluetooth headset"
            AudioDeviceInfo.TYPE_USB_HEADSET in types -> "USB headphones"
            AudioDeviceInfo.TYPE_WIRED_HEADSET in types ||
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES in types -> "Wired headphones"
            else -> "Built-in speakers"
        }
    }

    private fun nearestSegment(db: Float): Int = when {
        abs(db + 6f) <= 0.6f -> 0
        abs(db - 2f) <= 0.6f -> 2
        abs(db) <= 0.6f -> 1
        else -> -1
    }

    private fun segmented(options: List<String>, onSelect: (Int) -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = Theme.rounded(colors.surface, dp(12).toFloat(), colors.divider)
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        options.forEachIndexed { index, option ->
            val cell = label(option, 12f, colors.textSecondary).apply {
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(9), dp(4), dp(9))
                setOnClickListener { onSelect(index) }
                isClickable = true
            }
            row.addView(cell, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        refreshSegments(row, -1)
        return row
    }

    private fun refreshSegments(row: LinearLayout, selectedIndex: Int) {
        for (index in 0 until row.childCount) {
            val cell = row.getChildAt(index) as? TextView ?: continue
            val selected = index == selectedIndex
            cell.setTextColor(if (selected) colors.accent else colors.textSecondary)
            cell.background = if (selected) {
                Theme.rounded(colors.accentDim, dp(9).toFloat(), colors.accent)
            } else {
                null
            }
        }
    }

    private fun tintedSeekBar(min: Float, max: Float): SeekBar =
        SeekBar(this).apply {
            this.max = ((max - min) * 10).roundToInt()
            progressTintList = ColorStateList.valueOf(colors.accent)
            thumbTintList = ColorStateList.valueOf(colors.accent)
            progressBackgroundTintList = ColorStateList.valueOf(Theme.withAlpha(colors.textPrimary, 0x30))
            contentDescription = "Preamp"
        }

    private fun simpleListener(onChange: (Int) -> Unit): SeekBar.OnSeekBarChangeListener =
        object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) onChange(value)
            }

            override fun onStartTrackingTouch(bar: SeekBar) {}

            override fun onStopTrackingTouch(bar: SeekBar) {}
        }

    private fun iconButton(iconRes: Int, description: String, onClick: (View) -> Unit): ImageButton =
        ImageButton(this).apply {
            setImageResource(iconRes)
            setColorFilter(colors.textPrimary)
            background = null
            val pad = dp(12)
            setPadding(pad, pad, pad, pad)
            contentDescription = description
            setOnClickListener(onClick)
            Theme.pressable(this, 0.86f)
        }

    private fun label(text: String, size: Float, color: Int): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
        }

    private fun sectionLabel(text: String): TextView =
        label(text, 12f, colors.textSecondary).apply {
            letterSpacing = 0.08f
            setPadding(0, dp(16), 0, dp(8))
        }

    private fun divider(): View =
        View(this).apply {
            setBackgroundColor(colors.divider)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                max(1, dp(1))
            ).apply { topMargin = dp(16) }
        }

    private fun balanceLabel(value: Float): String {
        val pan = (value - 0.5f) * 2f
        val left = ((1f - max(0f, pan)) * 100).roundToInt()
        val right = ((1f - max(0f, -pan)) * 100).roundToInt()
        return "Left:$left, Right:$right"
    }

    private fun formatDb(db: Float): String =
        String.format(Locale.US, "%+.1f", db).replace("+0.0", "0.0")

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}
