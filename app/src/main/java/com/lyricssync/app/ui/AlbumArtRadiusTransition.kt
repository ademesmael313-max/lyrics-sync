package com.lyricssync.app.ui

import android.animation.Animator
import android.animation.ValueAnimator
import android.graphics.Outline
import android.transition.Transition
import android.transition.TransitionValues
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider

/** Animates the shared cover's clipped outline alongside its bounds. */
class AlbumArtRadiusTransition : Transition() {
    override fun captureStartValues(values: TransitionValues) = capture(values)
    override fun captureEndValues(values: TransitionValues) = capture(values)

    private fun capture(values: TransitionValues) {
        if (values.view.transitionName == "player_album_art") {
            values.values["lyricsSync:albumArtRadius"] =
                (values.view.getTag(com.lyricssync.app.R.id.album_art_corner_radius) as? Float) ?: 0f
        }
    }

    override fun createAnimator(
        sceneRoot: ViewGroup,
        startValues: TransitionValues?,
        endValues: TransitionValues?
    ): Animator? {
        if (startValues == null || endValues == null) return null
        val view = endValues.view
        val from = startValues.values["lyricsSync:albumArtRadius"] as? Float ?: return null
        val to = endValues.values["lyricsSync:albumArtRadius"] as? Float ?: return null
        return ValueAnimator.ofFloat(from, to).apply {
            addUpdateListener { animator ->
                val radius = animator.animatedValue as Float
                view.setTag(com.lyricssync.app.R.id.album_art_corner_radius, radius)
                view.clipToOutline = true
                view.outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(target: View, outline: Outline) {
                        outline.setRoundRect(0, 0, target.width, target.height, radius)
                    }
                }
                view.invalidate()
            }
        }
    }
}
