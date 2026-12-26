package app.onepod.player

import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.onepod.core.NavCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/** Touches on the wheel as Android hands them over, the ones it takes back among them. */
@RunWith(AndroidJUnit4::class)
class WheelTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val model get() = (instrumentation.targetContext.applicationContext as OnePodApplication).model

    private fun page(): String {
        var screen = ""
        instrumentation.runOnMainSync { screen = model.navigation.page.screen }
        return screen
    }

    /** A page MENU leads away from. */
    private fun leaveHome() {
        instrumentation.runOnMainSync { if (model.navigation.page.screen == "home") model.send(NavCommand.Select) }
        Thread.sleep(600)
    }

    /** A finger put down at a share of the screen's height, in the middle, and how that ends. */
    private fun ActivityScenario<MainActivity>.touch(down: Float, end: Int) {
        val start = SystemClock.uptimeMillis()
        for ((action, after) in listOf(MotionEvent.ACTION_DOWN to 0L, end to 80L)) {
            Thread.sleep(after)
            onActivity {
                val view = it.window.decorView
                val event = MotionEvent.obtain(start, start + after, action, view.width / 2f, view.height * down, 0)
                view.dispatchTouchEvent(event)
                event.recycle()
            }
        }
        Thread.sleep(300)
    }

    @Test
    fun aTouchTheSystemTakesAwayIsNoPress() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            Thread.sleep(1500)
            leaveHome()
            val before = page()
            // MENU is the first thing below the display that does something.
            val menu = (50..75).map { it / 100f }.firstOrNull { at ->
                scenario.touch(at, MotionEvent.ACTION_UP)
                page() != before
            }
            assertNotNull("a press on MENU goes back", menu)
            leaveHome()
            val here = page()
            scenario.touch(menu!!, MotionEvent.ACTION_CANCEL)
            assertEquals("a gesture of the system's that began on MENU", here, page())
        }
    }
}
