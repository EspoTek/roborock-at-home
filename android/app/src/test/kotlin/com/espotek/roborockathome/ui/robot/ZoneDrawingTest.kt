package com.espotek.roborockathome.ui.robot

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.espotek.roborockathome.core.map.FloorPlan
import com.espotek.roborockathome.core.map.fitZones
import com.espotek.roborockathome.core.state.Home
import com.espotek.roborockathome.core.state.HomeStore
import com.espotek.roborockathome.fixtures.Fixtures
import com.espotek.roborockathome.fixtures.TestFrame
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Drawing a zone on the plan and cleaning it, as on the page. */
@RunWith(RobolectricTestRunner::class)
class ZoneDrawingTest {
    @get:Rule
    val app = createAndroidComposeRule<ComponentActivity>()

    private var home by mutableStateOf(Fixtures.demo)

    private fun show(start: Home, store: () -> HomeStore = Fixtures::store) {
        home = start
        app.setContent { TestFrame { RobotInShell(home, remember { store() }) } }
    }

    private val inProgress = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "In progress")

    // A loop round the middle of the Living room on the ground floor's fitted plan.
    private fun livingRoomLoop() = app.loopRound(Fixtures.groundFloor, 17, 80f, 60f)

    @Test
    fun drawingLetsThePickedRoomsGoAndWaitsForALoop() {
        show(Fixtures.groundFloorHome)
        app.onNodeWithContentDescription(DRAW).assertIsOff()
        app.tapRooms(Fixtures.groundFloor, 19)
        app.onNodeWithText("Clean 1 room").assertExists()
        app.onNodeWithContentDescription(DRAW).performClick().assertIsOn()
        app.onNodeWithText("Kitchen").assertIsNotSelected()
        app.onNodeWithText(DRAW_A_ZONE).assertIsNotEnabled()
        app.onNodeWithContentDescription("Stop drawing").assertExists()
        // A tap on the plan while drawing picks no room.
        app.tapRooms(Fixtures.groundFloor, 19)
        app.onNodeWithText("Kitchen").assertIsNotSelected()
        app.onNodeWithText(DRAW_A_ZONE).assertIsNotEnabled()
        // Stop drawing goes back to the robot's actions.
        app.onNodeWithContentDescription("Stop drawing").performClick()
        app.onNodeWithContentDescription(DRAW).assertIsOff()
        app.onNodeWithText("Clean whole home").assertExists()
    }

    @Test
    fun aLoopBecomesTheZonesThePageWouldSendAndIsCleaned() {
        val sent = ArrayList<Request>()
        show(Fixtures.groundFloorHome) { Fixtures.acceptingStore(sent) }
        app.onNodeWithContentDescription(DRAW).performClick()
        app.onNodeWithContentDescription("Two passes").performClick()
        val loop = livingRoomLoop()
        app.drawOnPlan(loop)
        app.onNodeWithText(CLEAN_HERE).assertIsEnabled().performClick()

        val plan = Fixtures.groundFloorHome.plans.getValue("ground")
        val zones = fitZones(FloorPlan(plan.w, plan.h, plan.bytes), app.onMap(Fixtures.groundFloor, loop))
        assertTrue("A loop round the Living room has floor in it", zones.isNotEmpty())
        val request = sent.single()
        assertEquals("/api/robots/ground/command", request.url.encodedPath)
        val body = Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8()
        val rects = zones.joinToString(",") { "[${it.x0},${it.y0},${it.x1},${it.y1}]" }
        assertEquals("""{"command":"clean_zones","zones":[$rects],"repeat":2}""", body)

        // Taken: drawing is off, and the passes are back to one for whatever comes next.
        app.onNodeWithContentDescription(DRAW).assertIsOff()
        app.onNodeWithText("Clean whole home").assertExists()
        app.onNodeWithContentDescription(DRAW).performClick()
        app.onNodeWithContentDescription("One pass").assertIsSelected()
        app.onNodeWithText(DRAW_A_ZONE).assertIsNotEnabled()
    }

    @Test
    fun aLoopWithNoFloorInsideSaysSoAndKeepsTheLastZones() {
        show(Fixtures.groundFloorHome)
        app.onNodeWithContentDescription(DRAW).performClick()
        app.drawOnPlan(livingRoomLoop())
        app.onNodeWithText(CLEAN_HERE).assertIsEnabled()
        // The plan's corner is outside the floor plan.
        app.drawOnPlan(listOf(Offset(4f, 4f), Offset(30f, 4f), Offset(30f, 20f), Offset(4f, 20f)))
        app.onNodeWithText(NO_FLOOR_IN_LOOP).assertExists()
        app.onNodeWithText(CLEAN_HERE).assertIsEnabled()
    }

    @Test
    fun aSecondFingerLetsTheStrokeGoAndPinches() {
        show(Fixtures.groundFloorHome)
        app.onNodeWithContentDescription(DRAW).performClick()
        val loop = livingRoomLoop()
        app.onNodeWithContentDescription(PLAN).performTouchInput {
            down(0, loop[0])
            for (p in loop.subList(1, 12)) moveTo(0, p)
            down(1, loop[12])
            moveTo(1, loop[12] + Offset(120f, 80f))
            up(1)
            for (p in loop.subList(13, 24)) moveTo(0, p)
            up(0)
        }
        app.onNodeWithText(DRAW_A_ZONE).assertIsNotEnabled()
        app.onNodeWithContentDescription(DRAW).assertIsOn()
    }

    @Test
    fun aDragWhileDrawingDrawsAndThePageStaysPut() {
        show(Fixtures.groundFloorHome)
        app.onNodeWithContentDescription(DRAW).performClick()
        val plan = app.onNodeWithContentDescription(PLAN)
        val top = plan.fetchSemanticsNode().positionInRoot.y
        plan.performTouchInput { swipeUp(startY = centerY, endY = centerY - 300f) }
        app.waitForIdle()
        assertEquals(top, plan.fetchSemanticsNode().positionInRoot.y, 0.5f)
    }

    @Test
    fun aRoomChipLeavesDrawing() {
        show(Fixtures.groundFloorHome)
        app.onNodeWithContentDescription(DRAW).performClick()
        app.drawOnPlan(livingRoomLoop())
        app.onNodeWithText("Kitchen").performScrollTo().performClick()
        app.onNodeWithText("Kitchen").assertIsSelected()
        app.onNodeWithText("Clean 1 room").assertExists()
        app.onNodeWithContentDescription(DRAW).assertIsOff()
    }

    @Test
    fun anotherRobotDropsTheZone() {
        show(Fixtures.demo)
        app.onNodeWithContentDescription(DRAW).performClick()
        app.drawOnPlan(app.loopRound(Fixtures.demo.robots.first(), 16, 80f, 60f))
        app.onNodeWithText(CLEAN_HERE).assertExists()
        app.choose("Upstairs")
        app.choose("Downstairs")
        app.onNodeWithContentDescription(DRAW).assertIsOff()
        app.onNodeWithText(CLEAN_HERE).assertDoesNotExist()
    }

    @Test
    fun aZoneCleanStaysBusyUntilAnswered() {
        show(Fixtures.groundFloorHome)
        app.onNodeWithContentDescription(DRAW).performClick()
        app.drawOnPlan(livingRoomLoop())
        app.onNodeWithText(CLEAN_HERE).performClick()
        app.onNodeWithText(CLEAN_HERE).assert(inProgress)
    }

    @Test
    fun aRefusedZoneCleanKeepsTheZoneAndSaysWhy() {
        show(Fixtures.groundFloorHome) { Fixtures.refusingStore("Ground floor did not answer") }
        app.onNodeWithContentDescription(DRAW).performClick()
        app.drawOnPlan(livingRoomLoop())
        app.onNodeWithText(CLEAN_HERE).performClick()
        app.onNodeWithText("Ground floor did not answer").assertExists()
        app.onNodeWithText(CLEAN_HERE).assertIsEnabled()
        app.onNodeWithContentDescription(DRAW).assertIsOn()
    }

    @Test
    fun theZoneSurvivesRecreation() {
        val restoration = StateRestorationTester(app)
        home = Fixtures.groundFloorHome
        restoration.setContent { TestFrame { RobotInShell(home, remember { Fixtures.store() }) } }
        app.onNodeWithContentDescription(DRAW).performClick()
        app.drawOnPlan(livingRoomLoop())
        restoration.emulateSavedInstanceStateRestore()
        app.onNodeWithContentDescription(DRAW).assertIsOn()
        app.onNodeWithText(CLEAN_HERE).assertIsEnabled()
    }
}
