package app.onepod.player

import android.app.Activity
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.CompletableDeferred

/**
 * The screen is the player. Nothing is drawn around it, and the system bars stay out of the way.
 * It shows the process's one AppModel, and puts the system's permission questions on its behalf:
 * the phone's music library's, asked only when the listener connects it. The camera's is asked by
 * the camera screen itself, when Camera opens under Extras.
 */
class MainActivity : ComponentActivity() {
    private val model: AppModel get() = (application as OnePodApplication).model
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        asked?.complete(granted)
        asked = null
    }

    /** How this Activity asks for the phone's music. */
    private var asks: (suspend () -> Boolean)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        Fonts.install(assets)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        asks = {
            asked?.complete(false)
            val answer = CompletableDeferred<Boolean>()
            asked = answer
            permission.launch(PhoneLibrary.permission)
            answer.await()
        }
        model.phoneLibrary.requestPermission = asks
        setContent { RootView(model) }
        // One made again for a change of configuration was handed what it was opened with before.
        if (savedInstanceState == null) open(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        open(intent)
    }

    /**
     * Takes what another app opened with 1Pod or shared to it: files, or a podcast's feed. Files are
     * read only through the app that has them, never by a path. Brought back from the recent apps,
     * the player is handed the same again, and that is passed over.
     */
    private fun open(intent: Intent) {
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val data = intent.data
        val files = when (intent.action) {
            Intent.ACTION_VIEW -> listOfNotNull(data)
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) ?: emptyList()
            else -> return
        }
        model.opened(files.filter { it.scheme == "content" })
        if (intent.action == Intent.ACTION_VIEW && data?.scheme?.lowercase() in setOf("feed", "pcast", "itpc")) model.opened(data.toString())
    }

    override fun onDestroy() {
        // One that goes after another has come leaves that one's in place.
        if (!isChangingConfigurations && model.phoneLibrary.requestPermission === asks) {
            model.phoneLibrary.requestPermission = null
            asked?.complete(false)
            asked = null
        }
        super.onDestroy()
    }

    private companion object {
        /**
         * The answer the library is waiting for. It belongs to the process, not to one Activity: a
         * change of configuration while the question is up makes a new Activity, and the system
         * hands the answer to that one.
         */
        var asked: CompletableDeferred<Boolean>? = null
    }
}

/**
 * What every app icon opens: the player, in its own task. The icons are activity-aliases of this,
 * one per icon, and switching the icon disables the alias in use. A task started by that alias
 * would close with it, so the player's task is started from here instead, and this one goes at once.
 */
class Launcher : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}
