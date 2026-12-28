package app.onepod.player

import app.onepod.core.RadioList
import app.onepod.core.ServerStation
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** RadioDirectory against canned replies of the radio directory. */
class RadioTests {
    private val main = TestMain()
    private val root = temporaryFolder()

    @Before
    fun setUp() {
        TestWeb.install()
        TestWeb.reset()
    }

    @After
    fun tearDown() {
        main.close()
        TestWeb.reset()
    }

    private fun radio() = RadioDirectory(root, main.scope)

    private fun station(id: String, name: String) = """{"stationuuid":"$id","name":"$name","url_resolved":"https://radio.example.org/$id","countrycode":"NO"}"""

    private fun answer(vararg stations: String) = TestWeb.Canned(200, "[${stations.joinToString(",")}]".toByteArray(), "application/json")

    @Test
    fun aListIsReadOnceAnHour() {
        TestWeb.canned["all.api.radio-browser.info"] = { answer(station("u1", "Night Jazz")) }
        val radio = radio()
        var time = 10_000_000L
        radio.now = { time }
        val jazz = RadioList.Genre("Jazz")
        main.run { radio.load(jazz) }
        assertTrue(jazz in radio.loading)
        main.until(what = "the list") { radio.loading.isEmpty() }
        assertEquals(listOf("Night Jazz"), radio.lists[jazz]!!.map { it.name })
        assertTrue(TestWeb.sent.single().url.contains("tag=jazz"))
        assertEquals("1Pod", TestWeb.sent.single().header("User-Agent"))
        main.run { radio.load(jazz) }
        assertEquals(1, TestWeb.sent.size)
        // Later it is asked again, and keeps the rows it has when that fails.
        time += 3_600_001
        TestWeb.canned["all.api.radio-browser.info"] = { TestWeb.Canned(502) }
        main.run { radio.load(jazz) }
        main.until(what = "the answer") { radio.loading.isEmpty() }
        assertEquals(2, TestWeb.sent.size)
        assertEquals(1, radio.lists[jazz]!!.size)
        assertFalse(jazz in radio.failed)
        main.run { radio.load(RadioList.Popular) }
        main.until(what = "the failure") { radio.loading.isEmpty() }
        assertTrue(RadioList.Popular in radio.failed)
        assertNull(radio.lists[RadioList.Popular])
    }

    @Test
    fun aSearchLooksAtNamesAndThenAtKinds() {
        val asked = AtomicInteger()
        TestWeb.canned["all.api.radio-browser.info"] = { sent ->
            asked.incrementAndGet()
            if (sent.url.contains("name=jazz")) answer(station("u1", "Night Jazz")) else answer(station("u1", "Night Jazz"), station("u2", "Blue Hour"))
        }
        val radio = radio()
        main.run {
            radio.query = "ja"
            radio.query = "jazz"
        }
        assertTrue(radio.searching)
        main.until(what = "the results") { !radio.searching }
        assertEquals(listOf("Night Jazz", "Blue Hour"), radio.results.map { it.name })
        assertEquals(2, asked.get())
        TestWeb.canned["all.api.radio-browser.info"] = { answer() }
        main.run { radio.query = "jazzz" }
        main.until(what = "nothing") { !radio.searching }
        assertEquals("No stations found.", radio.searchNote)
        TestWeb.canned["all.api.radio-browser.info"] = { TestWeb.Canned(500) }
        main.run { radio.query = "jazz" }
        main.until(what = "the failure") { !radio.searching }
        assertEquals("Could not reach the radio directory.", radio.searchNote)
        main.run { radio.query = "j" }
        assertFalse(radio.searching)
        assertEquals("", radio.searchNote)
    }

    @Test
    fun aStationIsKeptUntilItIsLetGo() {
        val radio = radio()
        val station = ServerStation(id = "u1", name = "Night Jazz", address = "https://radio.example.org/u1")
        assertTrue(main.run { radio.toggle(station) })
        assertTrue(radio().saved.holds(station))
        assertFalse(main.run { radio.toggle(station) })
        assertTrue(radio().saved.stations.isEmpty())
        assertTrue(TestWeb.sent.isEmpty())
    }
}
