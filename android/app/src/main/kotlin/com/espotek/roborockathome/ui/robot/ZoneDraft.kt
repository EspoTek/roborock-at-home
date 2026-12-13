package com.espotek.roborockathome.ui.robot

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.espotek.roborockathome.core.map.FloorPlan
import com.espotek.roborockathome.core.map.ZoneRect
import com.espotek.roborockathome.core.map.fitZones
import kotlin.math.hypot

/** What the page says when a loop has no floor inside it. */
internal const val NO_FLOOR_IN_LOOP = "There is no floor inside that line. Draw round part of the floor."

// A point every 3 dp is plenty for a hand-drawn line.
private const val STROKE_STEP = 3.0

/**
 * A zone being drawn on one robot's plan, the page's `Z`. While [drawing] is on, one finger draws a
 * loop on the plan instead of moving it; letting go closes the loop and turns it into the [zones]
 * the robot will clean. Drawing again replaces them. Points are in map pixels, flat: x0, y0, x1, ...
 */
@Stable
internal class ZoneDraft {
    var drawing: Boolean by mutableStateOf(false)
        private set

    /** The line the finger is drawing now, or null between strokes. */
    var stroke: DoubleArray? by mutableStateOf(null)
        private set

    /** The loop the [zones] were made from, or null until there are zones. */
    var loop: DoubleArray? by mutableStateOf(null)
        private set

    var zones: List<ZoneRect> by mutableStateOf(emptyList())
        private set

    fun start() = reset(on = true)

    fun stop() = reset(on = false)

    private fun reset(on: Boolean) {
        drawing = on
        stroke = null
        loop = null
        zones = emptyList()
    }

    /** A finger has come down on map point ([x], [y]). */
    fun begin(x: Double, y: Double) {
        check(drawing) { "A stroke begins only while drawing is on" }
        stroke = doubleArrayOf(x, y)
    }

    /** The finger has moved to map point ([x], [y]); [scale] is dp per map pixel, as the plan is drawn. */
    fun to(x: Double, y: Double, scale: Double) {
        val s = checkNotNull(stroke) { "The finger moved with no stroke begun" }
        val n = s.size
        if (hypot(x - s[n - 2], y - s[n - 1]) * scale < STROKE_STEP) return
        stroke = s + doubleArrayOf(x, y)
    }

    /** A second finger has come down, or the gesture was taken away: the stroke goes, the last zones stay. */
    fun drop() {
        stroke = null
    }

    /**
     * The finger has lifted: the loop becomes the zones that fit it on [plan], or, when there is no
     * floor inside it, [onNoFloor] is told and the last zones stay. A stroke of fewer than three
     * points (a tap) changes nothing.
     */
    fun end(plan: FloorPlan, onNoFloor: () -> Unit) {
        val s = checkNotNull(stroke) { "The finger lifted with no stroke begun" }
        stroke = null
        if (s.size < 6) return
        val fitted = fitZones(plan, s)
        if (fitted.isEmpty()) {
            onNoFloor()
        } else {
            loop = s
            zones = fitted
        }
    }

    companion object {
        // Drawing, and the zones with their loop, survive rotation; a stroke in progress does not.
        val Saver = Saver<ZoneDraft, ArrayList<Any>>(
            save = { z ->
                arrayListOf(z.drawing, z.loop ?: DoubleArray(0), z.zones.flatMap { listOf(it.x0, it.y0, it.x1, it.y1) }.toIntArray())
            },
            restore = { saved ->
                ZoneDraft().apply {
                    drawing = saved[0] as Boolean
                    loop = (saved[1] as DoubleArray).takeIf { it.isNotEmpty() }
                    zones = (saved[2] as IntArray).toList().chunked(4).map { (x0, y0, x1, y1) -> ZoneRect(x0, y0, x1, y1) }
                }
            },
        )
    }
}

/** A zone draft for the robot on screen; it goes when another robot is chosen, as on the page. */
@Composable
internal fun rememberZoneDraft(): ZoneDraft = rememberSaveable(saver = ZoneDraft.Saver) { ZoneDraft() }
