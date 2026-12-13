package com.espotek.roborockathome.core.map

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The port turns loops into the page's zones: on each fixture plan, and on made-up plans for the edge cases. */
class ZonesGoldenTest {
    @Test
    fun loopsOnEachPlan() {
        for (name in Golden.MAPS) {
            val g = Golden.json("golden/zones/$name.json")
            val plan = Golden.plan(name)
            assertEquals(g.int("w"), plan.width)
            assertEquals(g.int("h"), plan.height)
            val cases = g.arr("cases").map { it.jsonObject }
            assertEquals(10, cases.size)
            for (case in cases) check(plan, case, "$name, ${case.name}")
        }
    }

    @Test
    fun edgeCasesOnMadeUpPlans() {
        val g = Golden.json("golden/zones/made.json")
        val plans = g.obj("plans").mapValues { (_, p) ->
            val w = p.jsonObject.int("w")
            val h = p.jsonObject.int("h")
            FloorPlan(w, h, ByteArray(w * h).also { b -> p.jsonObject.getValue("classes").runs().forEachIndexed { i, v -> b[i] = checkNotNull(v).toByte() } })
        }
        val cases = g.arr("cases").map { it.jsonObject }
        assertEquals(12, cases.size)
        for (case in cases) check(plans.getValue(case.getValue("plan").jsonPrimitive.content), case, "made, ${case.name}")
    }

    @Test
    fun theCombIsCutIntoAsManyZonesAsARobotTakes() {
        val case = Golden.json("golden/zones/made.json").arr("cases").map { it.jsonObject }.single { it.name == "comb" }
        assertEquals(ZONE_MAX, case.arr("zones").size)
    }

    private val JsonObject.name get() = getValue("name").jsonPrimitive.content

    private fun JsonElement.rects(): List<ZoneRect> = jsonArray.map { it.ints().let { (x0, y0, x1, y1) -> ZoneRect(x0, y0, x1, y1) } }

    private fun check(plan: FloorPlan, case: JsonObject, where: String) {
        val loop = case.arr("points").map { it.jsonPrimitive.double }.toDoubleArray()
        val mask = zoneMask(plan, loop)
        val expectedMask = case.getValue("mask").runs()
        assertEquals("$where: pixels in the mask", expectedMask.size, mask.size)
        val wrong = mask.indices.filter { mask[it].toInt() != expectedMask[it] }
        assertTrue(
            "$where: ${wrong.size} mask pixels differ, first: ${wrong.take(10).map { "(${it % plan.width}, ${it / plan.width})" }}",
            wrong.isEmpty(),
        )
        val (across, down) = bandsBothWays(plan, mask)
        for ((way, got) in listOf("across" to across, "down" to down)) {
            val expected = case.obj(way)
            assertEquals("$where: bands $way", expected.getValue("rects").rects(), got.rects)
            assertEquals("$where: cost $way", expected.double("cost"), got.cost, 0.0)
        }
        assertEquals("$where: zones", case.getValue("zones").rects(), fitZones(plan, loop))
    }
}
