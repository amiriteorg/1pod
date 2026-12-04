package app.onepod.player

import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The app opens. Run on the oldest Android it supports as well as the newest: 1.0 asked for a
 * cutout mode Android 10 does not know, and Android 10 refused to open it at all, which no JVM
 * test and no lint check could see.
 */
@RunWith(AndroidJUnit4::class)
class LaunchTest {
    @Test
    fun thePlayerOpens() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            scenario.onActivity { activity -> assertFalse(activity.isFinishing) }
        }
    }
}
