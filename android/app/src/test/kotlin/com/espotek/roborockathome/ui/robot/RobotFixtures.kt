package com.espotek.roborockathome.ui.robot

import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.espotek.roborockathome.core.model.Robot
import com.espotek.roborockathome.core.state.Home
import com.espotek.roborockathome.core.state.HomeStore
import com.espotek.roborockathome.fixtures.Fixtures
import com.espotek.roborockathome.ui.shell.Shell
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** The Robot screen as people see it, in the shell with its bottom bar and messages. */
@Composable
fun RobotInShell(home: Home, store: HomeStore) = Shell(home, store, Fixtures.SERVER_URL, onSignOut = {})

const val PLAN = "Floor plan. Tap a room to select it."

/** Picks [robot] in the switcher. */
internal fun SemanticsNodeInteractionsProvider.choose(robot: String) {
    onNode(hasContentDescription("$robot,", substring = true)).performClick()
}

/** Taps the plan where the name of each of [rooms] goes, the plan being fitted. */
internal fun SemanticsNodeInteractionsProvider.tapRooms(robot: Robot, vararg rooms: Int) {
    val plan = onNodeWithContentDescription(PLAN)
    for (id in rooms) {
        val at = roomOnScreen(robot, id)
        plan.performTouchInput { click(at) }
    }
}

/** Where, on the fitted plan, in px from its corner, the name of [robot]'s room [id] goes. */
internal fun SemanticsNodeInteractionsProvider.roomOnScreen(robot: Robot, id: Int): Offset {
    val node = onNodeWithContentDescription(PLAN).fetchSemanticsNode()
    val d = node.layoutInfo.density.density.toDouble()
    val map = checkNotNull(robot.map)
    val view = PlanFrame(node.size.width / d, node.size.height / d, map.w, map.h).fitted()
    val g = map.rooms.getValue(id)
    return Offset(((g.cx * view.scale + view.tx) * d).toFloat(), ((g.cy * view.scale + view.ty) * d).toFloat())
}

/** The toggle that turns drawing a zone on and off. */
const val DRAW = "Draw a zone to clean"

/** A loop of [n] points round the middle of [robot]'s room [id] on the fitted plan, [rx] by [ry] px, in px from the plan's corner. */
internal fun SemanticsNodeInteractionsProvider.loopRound(robot: Robot, id: Int, rx: Float, ry: Float, n: Int = 24): List<Offset> {
    val c = roomOnScreen(robot, id)
    return List(n) { k ->
        val a = 2 * PI * k / n
        Offset(c.x + rx * cos(a).toFloat(), c.y + ry * sin(a).toFloat())
    }
}

/** Draws through [points] on the plan with one finger, and lifts it unless [lift] is false. */
internal fun SemanticsNodeInteractionsProvider.drawOnPlan(points: List<Offset>, lift: Boolean = true) {
    onNodeWithContentDescription(PLAN).performTouchInput {
        down(points[0])
        for (p in points.drop(1)) moveTo(p)
        if (lift) up()
    }
}

/** [points] on the fitted plan of [robot], in px from its corner, as map pixels: x0, y0, x1, ... */
internal fun SemanticsNodeInteractionsProvider.onMap(robot: Robot, points: List<Offset>): DoubleArray {
    val node = onNodeWithContentDescription(PLAN).fetchSemanticsNode()
    val d = node.layoutInfo.density.density.toDouble()
    val map = checkNotNull(robot.map)
    val view = PlanFrame(node.size.width / d, node.size.height / d, map.w, map.h).fitted()
    return points.flatMap { listOf(view.mapX(it.x / d), view.mapY(it.y / d)) }.toDoubleArray()
}
