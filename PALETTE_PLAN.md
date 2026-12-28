# Now Playing palette transition plan

## Plain-English plan

Keep one 600 ms palette animator in `NowPlayingActivity`. Each animation frame
starts from the last colors actually painted, interpolates all three opaque wash
stops and every requested chrome color, and then paints that complete frame.
A track skip cancels the old animator immediately; stale animator callbacks are
ignored. The first static frame and the first artwork palette are immediate, an
identical settled frame is a no-op, and disabled system animations cause an
immediate frame. Pause, finish, and destroy cancel the animator; resume reuses
the loaded cover and reapplies theme/dynamic-color settings immediately.

The existing wash `GradientDrawable` and bottom-bar drawable are reused. The
wash and its stops remain opaque. The mood engine still runs its backdrop and
badge, but it is no longer given the title view, so it cannot overwrite the
palette-owned title color.

## Contrast mechanism

For every frame, the activity samples the three-stop wash at the actual title
and artist view positions (and re-resolves after layout or scrolling). Mini-bar
title and artist colors are checked against the actual bottom-bar fill. WCAG
relative luminance is used to calculate contrast. The interpolated theme color
is retained when it reaches 4.5:1; otherwise it is moved toward the safer
black/white endpoint and the result is checked again, with a verified endpoint
fallback. This checks intermediate frames rather than only the two endpoints.
The opaque wash is the top background layer; the mood backdrop remains behind
it and continues its own animation without changing that background or title.

## Exact file-by-file changes

### `app/src/main/java/com/lyricssync/app/NowPlayingActivity.kt`

The complete zero-context unified diff below is the old/new code change against
base commit `961ce1d689533004d080be902b73f184923bce10`. If applying the embedded patch
manually, use `git apply --unidiff-zero` because it intentionally has zero context.

```diff
diff --git a/app/src/main/java/com/lyricssync/app/NowPlayingActivity.kt b/app/src/main/java/com/lyricssync/app/NowPlayingActivity.kt
index 444cc43..a7bc7e5 100644
--- a/app/src/main/java/com/lyricssync/app/NowPlayingActivity.kt
+++ b/app/src/main/java/com/lyricssync/app/NowPlayingActivity.kt
@@ -80,0 +81 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
+    private var artworkRequest = 0L
@@ -87,0 +89,5 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
+    private var paletteScreenVisible = true
+    private var paletteResumeImmediate = false
+    private var currentArtwork: android.graphics.Bitmap? = null
+    private var paletteArtworkReady = false
+    private var paletteArtworkApplied = false
@@ -118 +123,0 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-        bind()
@@ -119,0 +125 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
+        bind()
@@ -185,0 +192,4 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
+        // Paint an opaque theme wash immediately; the first artwork frame reuses
+        // this drawable and snaps to its palette without an entrance animation.
+        wash.background = Theme.wash(colors.surface, colors.surfaceAlt, colors.background)
+        wash.alpha = 1f
@@ -200 +209,0 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-        seek.setColors(Theme.colors(this).accent, 0x66FFFFFF, 0x33FFFFFF)
@@ -215,0 +225,19 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
+        // Establish readable theme colors immediately, even while artwork is
+        // decoding. The first artwork palette is still a snap, not a morph.
+        applyStaticWash(immediate = true)
+
+        // The wash is a vertical gradient, so scrolling or the first layout can
+        // change the colour behind the title. Re-resolve only the current frame;
+        // this does not start a second animator or replace the gradient.
+        wash.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
+            activePaletteFrame?.let { applyPaletteFrame(it) }
+        }
+        title.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
+            activePaletteFrame?.let { applyPaletteFrame(it) }
+        }
+        artist.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
+            activePaletteFrame?.let { applyPaletteFrame(it) }
+        }
+        findViewById<android.widget.ScrollView>(R.id.npScroll).setOnScrollChangeListener {
+                _, _, _, _, _ -> activePaletteFrame?.let { applyPaletteFrame(it) }
+            }
@@ -371,0 +400,2 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
+            // This listener replaces the fallback one installed in bind().
+            activePaletteFrame?.let { applyPaletteFrame(it) }
@@ -552,2 +582,9 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-        val radius = 20f * resources.displayMetrics.density
-        bottomBarGradient = Theme.roundedTop(colors.surface, radius, colors.divider)
+        if (!::bottomBarGradient.isInitialized) {
+            val radius = 20f * resources.displayMetrics.density
+            bottomBarGradient = Theme.roundedTop(colors.surface, radius, colors.divider)
+        } else {
+            // The fill is palette-animated; only the theme divider is refreshed here.
+            bottomBarGradient.setStroke(1, colors.divider)
+        }
+        // Keep the same drawable for the whole screen. Palette frames update its
+        // fill; styleBar must not replace it while a colour morph is running.
@@ -556,7 +592,0 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-        barTitle.setTextColor(colors.textPrimary)
-        barArtist.setTextColor(colors.textSecondary)
-        val tint = android.content.res.ColorStateList.valueOf(colors.accent)
-        barSeek.progressTintList = tint
-        barSeek.thumbTintList = tint
-        barSeek.progressBackgroundTintList =
-            android.content.res.ColorStateList.valueOf(Theme.withAlpha(colors.textPrimary, 0x30))
@@ -602,2 +632,3 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-        // Title colour follows the mood, so the screen reads as one surface.
-        mood = com.lyricssync.app.mood.MoodShell(this, prefs, layer, null, badge, null, title).also {
+        // The palette animator owns title colour. The mood engine still owns the
+        // backdrop and badge, but must not recolor the title independently.
+        mood = com.lyricssync.app.mood.MoodShell(this, prefs, layer, null, badge, null, null).also {
@@ -725,0 +757,6 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
+            artworkRequest++
+            cancelPaletteAnimation()
+            targetPaletteFrame = null
+            lastTrackKey = null
+            currentArtwork = null
+            paletteArtworkReady = true
@@ -738,0 +776 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
+            applyStaticWash()
@@ -764 +802,8 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-        if (forceArt || key != lastTrackKey) {
+        val keyChanged = key != lastTrackKey
+        if (forceArt || keyChanged) {
+            // An actual skip cancels the old colour timeline immediately. The last
+            // painted frame remains the starting point when the new cover arrives.
+            if (keyChanged) {
+                cancelPaletteAnimation()
+                targetPaletteFrame = null
+            }
@@ -765,0 +811,3 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
+            currentArtwork = null
+            paletteArtworkReady = false
+            val request = ++artworkRequest
@@ -767 +815,3 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-                if (isFinishing || key != lastTrackKey) return@load
+                if (isFinishing || isDestroyed || request != artworkRequest || key != lastTrackKey) return@load
+                currentArtwork = bitmap
+                paletteArtworkReady = true
@@ -771 +821,3 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-                    if (isFinishing || key != lastTrackKey) return@postDelayed
+                    if (isFinishing || isDestroyed || request != artworkRequest || key != lastTrackKey) {
+                        return@postDelayed
+                    }
@@ -778 +830,2 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-                if (prefs.dynamicColors) applyPalette(bitmap) else applyStaticWash()
+                val immediate = paletteResumeImmediate
+                if (prefs.dynamicColors) applyPalette(bitmap, immediate) else applyStaticWash(immediate)
@@ -780,2 +833,2 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-        } else if (!prefs.dynamicColors) {
-            applyStaticWash()
+        } else {
+            refreshPalette()
@@ -809 +862,4 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-        val text: Int,
+        val titleText: Int,
+        val artistText: Int,
+        val barTitleText: Int,
+        val barArtistText: Int,
@@ -818 +874 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-    private fun applyPalette(bitmap: android.graphics.Bitmap?) {
+    private fun applyPalette(bitmap: android.graphics.Bitmap?, immediate: Boolean = false) {
@@ -822 +878,2 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-            bottomBarColor = palette.primary
+            bottomBarColor = palette.primary,
+            immediate = immediate
@@ -823,0 +881 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
+        if (!isFinishing && !isDestroyed) paletteArtworkApplied = true
@@ -826 +884 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-    private fun applyStaticWash() {
+    private fun applyStaticWash(immediate: Boolean = false) {
@@ -829 +887,2 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-            bottomBarColor = colors.surface
+            bottomBarColor = colors.surface,
+            immediate = immediate
@@ -833,10 +892,28 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-    /** All Now Playing color changes share one timeline, including every gradient stop. */
-    private fun applyColorFrame(rawStops: IntArray, bottomBarColor: Int) {
-        val foreground = colors.textPrimary
-        val targetStops = IntArray(3) { index -> ensureBackgroundContrast(rawStops[index], foreground) }
-        val target = PaletteFrame(
-            stops = targetStops,
-            text = foreground,
-            status = targetStops[0],
-            navigation = ensureBackgroundContrast(colors.background, foreground),
-            bottomBar = ensureBackgroundContrast(bottomBarColor, foreground),
+    /** Reuse the loaded cover when returning from Settings or another screen. */
+    private fun refreshPalette(immediate: Boolean = false) {
+        if (isFinishing || isDestroyed) return
+        if (!prefs.dynamicColors) {
+            applyStaticWash(immediate || paletteResumeImmediate)
+        } else if (paletteArtworkReady) {
+            applyPalette(currentArtwork, immediate || paletteResumeImmediate)
+        } else {
+            // Theme.apply() also paints the system bars. Restore the last visible
+            // palette while a new cover is pending, without clearing the
+            // immediate-on-resume flag for the eventual cover callback.
+            if (paletteAnimator == null) activePaletteFrame?.let { applyPaletteFrame(it) }
+        }
+        // With artwork still loading, paletteResumeImmediate stays set so the
+        // eventual callback also snaps instead of animating after a resume.
+    }
+
+    private fun newPaletteFrame(rawStops: IntArray, bottomBarColor: Int): PaletteFrame {
+        val stops = IntArray(3) { index -> opaque(rawStops[index]) }
+        return PaletteFrame(
+            stops = stops,
+            titleText = colors.textPrimary,
+            artistText = colors.textSecondary,
+            barTitleText = colors.textPrimary,
+            barArtistText = colors.textSecondary,
+            status = stops[0],
+            navigation = opaque(colors.background),
+            bottomBar = opaque(bottomBarColor),
@@ -844,2 +921,2 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-            seekIdle = Theme.withAlpha(foreground, 0x66),
-            seekTrack = Theme.withAlpha(foreground, 0x33)
+            seekIdle = Theme.withAlpha(colors.textPrimary, 0x66),
+            seekTrack = Theme.withAlpha(colors.textPrimary, 0x33)
@@ -846,0 +924 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
+    }
@@ -847,0 +926,5 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
+    /** All Now Playing color changes share one timeline, including every gradient stop. */
+    private fun applyColorFrame(rawStops: IntArray, bottomBarColor: Int, immediate: Boolean = false) {
+        if (isFinishing || isDestroyed) return
+        val requested = newPaletteFrame(rawStops, bottomBarColor)
+        val target = resolvePaletteFrame(requested)
@@ -849,5 +932,12 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-        if (targetPaletteFrame?.let { sameFrame(it, target) } == true) return
-        if (from != null && sameFrame(from, target)) {
-            paletteAnimator?.cancel()
-            paletteAnimator = null
-            targetPaletteFrame = target
+        val snap = immediate || paletteResumeImmediate || !paletteScreenVisible
+        if (snap) paletteResumeImmediate = false
+        val running = paletteAnimator
+        val animationsEnabled = systemAnimationsEnabled()
+
+        // If the same destination is already running, do not restart its clock.
+        if (!snap && running != null && animationsEnabled &&
+            targetPaletteFrame?.let { sameFrame(it, requested) } == true
+        ) return
+        // A genuinely identical settled frame is a no-op.
+        if (!snap && running == null && from != null && sameFrame(from, target)) {
+            targetPaletteFrame = requested
@@ -856,2 +945,0 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-        paletteAnimator?.cancel()
-        paletteAnimator = null
@@ -859 +947,5 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-        if (!paletteInitialized || from == null || !systemAnimationsEnabled()) {
+        // Cancel before replacing the animator. Its last update is the visible
+        // starting frame, even when this is a rapid sequence of track skips.
+        cancelPaletteAnimation()
+        val firstArtworkFrame = paletteArtworkReady && prefs.dynamicColors && !paletteArtworkApplied
+        if (snap || !paletteInitialized || firstArtworkFrame || from == null || !animationsEnabled) {
@@ -861 +953 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-            targetPaletteFrame = target
+            targetPaletteFrame = requested
@@ -865,28 +957,11 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-        targetPaletteFrame = target
-
-        val startStops = from.stops.copyOf()
-        paletteAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
-            duration = COLOR_MORPH_DURATION_MS
-            interpolator = android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f)
-            addUpdateListener { animator ->
-                val fraction = animator.animatedValue as Float
-                for (i in animatedWashStops.indices) {
-                    val mixed = mixArgb(startStops[i], target.stops[i], fraction)
-                    animatedWashStops[i] = ensureBackgroundContrast(mixed, target.text)
-                }
-                applyPaletteFrame(
-                    target.copy(
-                        stops = animatedWashStops,
-                        text = mixArgb(from.text, target.text, fraction),
-                        status = mixArgb(from.status, target.status, fraction),
-                        navigation = mixArgb(from.navigation, target.navigation, fraction),
-                        bottomBar = ensureBackgroundContrast(
-                            mixArgb(from.bottomBar, target.bottomBar, fraction), target.text
-                        ),
-                        seekAccent = mixArgb(from.seekAccent, target.seekAccent, fraction),
-                        seekIdle = mixArgb(from.seekIdle, target.seekIdle, fraction),
-                        seekTrack = mixArgb(from.seekTrack, target.seekTrack, fraction)
-                    )
-                )
-            }
-            start()
+        targetPaletteFrame = requested
+
+        val start = from.copy(stops = from.stops.copyOf())
+        val animator = ValueAnimator.ofFloat(0f, 1f)
+        animator.duration = COLOR_MORPH_DURATION_MS
+        animator.interpolator = android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f)
+        animator.addUpdateListener { changed ->
+            // A cancelled animator must never paint over a newer track's frame.
+            if (paletteAnimator !== animator) return@addUpdateListener
+            val fraction = changed.animatedValue as Float
+            applyPaletteFrame(interpolatePaletteFrame(start, target, fraction))
@@ -893,0 +969,14 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
+        animator.addListener(object : android.animation.AnimatorListenerAdapter() {
+            override fun onAnimationCancel(animation: android.animation.Animator) {
+                if (paletteAnimator === animator) paletteAnimator = null
+            }
+
+            override fun onAnimationEnd(animation: android.animation.Animator) {
+                if (paletteAnimator !== animator) return
+                paletteAnimator = null
+                applyPaletteFrame(target)
+                targetPaletteFrame = requested
+            }
+        })
+        paletteAnimator = animator
+        animator.start()
@@ -896,0 +986,45 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
+    private fun cancelPaletteAnimation() {
+        val running = paletteAnimator
+        // Clear the identity first so cancel callbacks cannot affect a new frame.
+        paletteAnimator = null
+        running?.cancel()
+    }
+
+    private fun stopPaletteForExit() {
+        paletteScreenVisible = false
+        paletteResumeImmediate = false
+        cancelPaletteAnimation()
+        targetPaletteFrame = null
+    }
+
+    private fun interpolatePaletteFrame(from: PaletteFrame, to: PaletteFrame, fraction: Float): PaletteFrame =
+        PaletteFrame(
+            stops = IntArray(3) { index -> mixArgb(from.stops[index], to.stops[index], fraction) },
+            titleText = mixArgb(from.titleText, to.titleText, fraction),
+            artistText = mixArgb(from.artistText, to.artistText, fraction),
+            barTitleText = mixArgb(from.barTitleText, to.barTitleText, fraction),
+            barArtistText = mixArgb(from.barArtistText, to.barArtistText, fraction),
+            status = mixArgb(from.status, to.status, fraction),
+            navigation = mixArgb(from.navigation, to.navigation, fraction),
+            bottomBar = mixArgb(from.bottomBar, to.bottomBar, fraction),
+            seekAccent = mixArgb(from.seekAccent, to.seekAccent, fraction),
+            seekIdle = mixArgb(from.seekIdle, to.seekIdle, fraction),
+            seekTrack = mixArgb(from.seekTrack, to.seekTrack, fraction)
+        )
+
+    /** Resolve text against the colours actually visible behind each view. */
+    private fun resolvePaletteFrame(frame: PaletteFrame): PaletteFrame {
+        val stops = IntArray(3) { index -> opaque(frame.stops[index]) }
+        val bottomBar = opaque(frame.bottomBar)
+        return frame.copy(
+            stops = stops,
+            titleText = legibleText(backgroundBehind(title, stops), frame.titleText),
+            artistText = legibleText(backgroundBehind(artist, stops), frame.artistText),
+            barTitleText = legibleText(bottomBar, frame.barTitleText),
+            barArtistText = legibleText(bottomBar, frame.barArtistText),
+            status = stops[0],
+            navigation = opaque(frame.navigation),
+            bottomBar = bottomBar
+        )
+    }
+
@@ -898 +1032,2 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-        for (i in animatedWashStops.indices) animatedWashStops[i] = frame.stops[i]
+        val resolved = resolvePaletteFrame(frame)
+        for (i in animatedWashStops.indices) animatedWashStops[i] = resolved.stops[i]
@@ -906,0 +1042,2 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
+        // Both the drawable and the view stay fully opaque throughout the morph.
+        gradient.setAlpha(255)
@@ -910,5 +1047,5 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-        title.setTextColor(frame.text)
-        artist.setTextColor(frame.text)
-        barTitle.setTextColor(frame.text)
-        barArtist.setTextColor(frame.text)
-        bottomBarGradient.setColor(frame.bottomBar)
+        title.setTextColor(resolved.titleText)
+        artist.setTextColor(resolved.artistText)
+        barTitle.setTextColor(resolved.barTitleText)
+        barArtist.setTextColor(resolved.barArtistText)
+        bottomBarGradient.setColor(resolved.bottomBar)
@@ -916,11 +1053,25 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-        seek.setColors(frame.seekAccent, frame.seekIdle, frame.seekTrack)
-        barSeek.progressTintList = ColorStateList.valueOf(frame.seekAccent)
-        barSeek.thumbTintList = ColorStateList.valueOf(frame.seekAccent)
-        barSeek.progressBackgroundTintList = ColorStateList.valueOf(frame.seekTrack)
-        window.statusBarColor = frame.status
-        window.navigationBarColor = frame.navigation
-        @Suppress("DEPRECATION")
-        window.decorView.systemUiVisibility =
-            if (colors.isLight) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0
-
-        activePaletteFrame = frame.copy(stops = animatedWashStops)
+        seek.setColors(resolved.seekAccent, resolved.seekIdle, resolved.seekTrack)
+        barSeek.progressTintList = ColorStateList.valueOf(resolved.seekAccent)
+        barSeek.thumbTintList = ColorStateList.valueOf(resolved.seekAccent)
+        barSeek.progressBackgroundTintList = ColorStateList.valueOf(resolved.seekTrack)
+        window.statusBarColor = resolved.status
+        window.navigationBarColor = resolved.navigation
+
+        // Choose status icons from the animated status-bar colour, not just the
+        // theme endpoint, so a light artwork stop does not get white icons.
+        val lightStatusIcons = contrastRatio(resolved.status, Color.BLACK) >=
+            contrastRatio(resolved.status, Color.WHITE)
+        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
+            window.insetsController?.setSystemBarsAppearance(
+                if (lightStatusIcons) android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS else 0,
+                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
+            )
+        } else {
+            @Suppress("DEPRECATION")
+            window.decorView.systemUiVisibility =
+                if (lightStatusIcons) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0
+        }
+
+        // Never retain the mutable animator buffer. A cancelled animation must
+        // resume from exactly the colors painted on its last visible frame.
+        activePaletteFrame = resolved.copy(stops = resolved.stops.copyOf())
@@ -930 +1081,3 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-        a.stops.contentEquals(b.stops) && a.text == b.text && a.status == b.status &&
+        a.stops.contentEquals(b.stops) && a.titleText == b.titleText &&
+            a.artistText == b.artistText && a.barTitleText == b.barTitleText &&
+            a.barArtistText == b.barArtistText && a.status == b.status &&
@@ -941,4 +1094,34 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-    /** Adjust only as much as necessary toward black/white to keep WCAG AA text contrast. */
-    private fun ensureBackgroundContrast(background: Int, foreground: Int): Int {
-        if (contrastRatio(background, foreground) >= MIN_TEXT_CONTRAST) return background
-        val target = if (relativeLuminance(foreground) < 0.5) Color.WHITE else Color.BLACK
+    /** Colour at the centre of [view] in the opaque three-stop wash. */
+    private fun backgroundBehind(view: View, stops: IntArray): Int {
+        if (!wash.isAttachedToWindow || !view.isAttachedToWindow ||
+            wash.height <= 0 || view.height <= 0
+        ) return stops[1]
+        val washPosition = IntArray(2)
+        val viewPosition = IntArray(2)
+        wash.getLocationOnScreen(washPosition)
+        view.getLocationOnScreen(viewPosition)
+        val centerY = viewPosition[1] + view.height * 0.5f - washPosition[1]
+        return gradientColorAt(stops, centerY / wash.height)
+    }
+
+    /** GradientDrawable's three colours are distributed at 0, 0.5 and 1. */
+    private fun gradientColorAt(stops: IntArray, fraction: Float): Int {
+        val position = fraction.coerceIn(0f, 1f)
+        return if (position <= 0.5f) {
+            mixArgb(stops[0], stops[1], position * 2f)
+        } else {
+            mixArgb(stops[1], stops[2], (position - 0.5f) * 2f)
+        }
+    }
+
+    /**
+     * Keep the preferred theme colour when possible. If an interpolated colour
+     * is unreadable, move only toward the safer black/white endpoint and verify
+     * the resulting frame; the endpoint fallback guarantees WCAG AA contrast.
+     */
+    private fun legibleText(background: Int, preferred: Int): Int {
+        val color = opaque(preferred)
+        if (contrastRatio(background, color) >= MIN_TEXT_CONTRAST) return color
+        val whiteRatio = contrastRatio(background, Color.WHITE)
+        val blackRatio = contrastRatio(background, Color.BLACK)
+        val target = if (whiteRatio >= blackRatio) Color.WHITE else Color.BLACK
@@ -949 +1132 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-            if (contrastRatio(mixArgb(background, target, mid), foreground) >= MIN_TEXT_CONTRAST) {
+            if (contrastRatio(background, mixArgb(color, target, mid)) >= MIN_TEXT_CONTRAST) {
@@ -955 +1138,4 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-        return mixArgb(background, target, high)
+        val adjusted = mixArgb(color, target, high)
+        // The binary search is only an optimisation; never return an unverified
+        // colour if a platform color-rounding edge case defeats it.
+        return if (contrastRatio(background, adjusted) >= MIN_TEXT_CONTRAST) adjusted else target
@@ -957,0 +1144,2 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
+    private fun opaque(color: Int): Int = color or 0xFF000000.toInt()
+
@@ -1064,0 +1253,5 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
+    override fun onPause() {
+        stopPaletteForExit()
+        super.onPause()
+    }
+
@@ -1066,0 +1260,7 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
+        val resumeImmediate = hasResumedOnce
+        // Render while hidden so a cached cover cannot start a second timeline
+        // during resume. A pending cover inherits the same immediate flag.
+        cancelPaletteAnimation()
+        targetPaletteFrame = null
+        paletteScreenVisible = false
+        paletteResumeImmediate = resumeImmediate
@@ -1074,0 +1275,2 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
+        refreshPalette(immediate = resumeImmediate)
+        paletteScreenVisible = true
@@ -1077,0 +1280,2 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
+        // Invalidate pending artwork as well as stopping the color animator.
+        artworkRequest++
@@ -1081,2 +1285 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-        paletteAnimator?.cancel()
-        paletteAnimator = null
+        stopPaletteForExit()
@@ -1101 +1304,3 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
-        // Do not let a playback animator keep scaling the screen during its exit.
+        // Do not let a playback, artwork, or palette callback draw during exit.
+        artworkRequest++
+        stopPaletteForExit()
```

### Other files

No changes are needed in `activity_now_playing.xml`, `Theme.kt`, `Artwork.kt`,
`HeatmapSeekBar.kt`, `MoodShell.kt`, `MoodBackdrop.kt`, `Prefs.kt`, or
`SettingsActivity.kt`. All referenced files and view IDs were present. No
libraries or dependencies were added.

## Phone testing checklist

- [ ] First open with an already cached cover: correct colors appear immediately;
  there is no 600 ms entrance color morph.
- [ ] First open with a slow cover and with no cover: the static/default palette
  is readable immediately, the missing-cover palette is used, and the wash never
  becomes transparent.
- [ ] Start a color morph and skip midway: the old animator stops, the new morph
  starts from the colors visible at the skip, and the final track wins.
- [ ] Perform ten rapid skips: no stale cover or palette callback repaints a
  newer track; the final frame is correct and fully opaque.
- [ ] Reapply the same colors or revisit an identical palette: no new animator
  or visible restart occurs.
- [ ] Test very light, very dark, and grayscale covers in Dark, Black (AMOLED),
  and Light themes. Title and artist remain readable throughout the transition;
  status icons and both seek bars follow the same frames.
- [ ] Turn artwork colors off and on in Settings. Off uses the static theme wash;
  on reuses the current cover. Returning to Now Playing shows the correct frame
  immediately.
- [ ] Set both system animator and transition animation scales to off. Palette
  changes snap immediately; restoring them restores the 600 ms transition.
- [ ] Leave during a morph using Back, Collapse, swipe dismissal, Settings,
  recent apps, and rotation. No palette animator keeps drawing after exit, and
  returning shows the current correct colors.
- [ ] With the mood engine enabled, confirm the backdrop/badge continue operating
  and mood updates never recolor the title away from the palette frame.
- [ ] Scroll while a morph is running and after it finishes. The title/artist
  contrast is recalculated at their actual positions without replacing the wash
  drawable.

## Validation performed

- `git diff --check` passed.
- All 123 resource XML files parsed successfully; required palette view IDs were
  verified in `activity_now_playing.xml`.
- A randomized Python model of the contrast calculation passed 100,000 color
  pairs; the lowest calculated ratio was just above 4.5:1.
- Android compilation, unit tests, and on-device validation were not run because
  this environment has no Java runtime, `kotlinc`, Android SDK, or `adb`.
  Use the phone checklist above for device validation.
