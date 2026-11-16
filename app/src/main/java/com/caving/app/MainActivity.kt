package com.caving.app

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.caving.app.cave.CaveModeActivity
import com.caving.app.main.CaveChecklistScreen
import com.caving.app.main.ContactsScreen
import com.caving.app.main.LibraryScreen
import com.caving.app.notes.NoteEditor
import com.caving.app.trip.TripSummaryScreen
import com.caving.app.ui.theme.CaveTheme
import com.caving.app.viewer.ViewerScreen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/** Normal (above-ground) mode: library management, import, trip preparation. */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = container

        // If a trip is in progress, always go straight back to cave mode.
        if (runBlocking { c.prefs.caveState.first().active }) {
            startActivity(Intent(this, CaveModeActivity::class.java))
            finish()
            return
        }

        enableEdgeToEdge(SystemBarStyle.dark(Color.BLACK), SystemBarStyle.dark(Color.BLACK))
        val showSummary = intent.getBooleanExtra(EXTRA_SHOW_SUMMARY, false)
        setContent {
            CaveTheme {
                MainNav(c, showSummary) {
                    startActivity(Intent(this, CaveModeActivity::class.java))
                    finish()
                }
            }
        }
    }

    companion object {
        const val EXTRA_SHOW_SUMMARY = "show_summary"
    }
}

private fun enc(s: String) = Uri.encode(s)

private fun NavHostController.openFolder(rel: String) = navigate("lib?path=${enc(rel)}")

@Composable
private fun MainNav(c: AppContainer, showSummary: Boolean, startCaveMode: () -> Unit) {
    val nav = rememberNavController()
    val pathArg = listOf(navArgument("path") { type = NavType.StringType; defaultValue = "" })

    NavHost(nav, startDestination = if (showSummary) "summary" else "lib?path=") {
        composable("lib?path={path}", arguments = pathArg) { e ->
            val rel = e.arguments?.getString("path").orEmpty()
            LibraryScreen(
                container = c,
                rel = rel,
                onOpenFolder = { nav.openFolder(it) },
                onOpenFile = { nav.navigate("view?path=${enc(it)}") },
                onEditNote = { nav.navigate("note?path=${enc(it)}") },
                onBack = { nav.popBackStack() },
                onEnterCave = { nav.navigate("checklist?path=${enc(it)}") },
                onContacts = { nav.navigate("contacts") },
                onLastTrip = { nav.navigate("summary") },
            )
        }
        composable("view?path={path}", arguments = pathArg) { e ->
            ViewerScreen(
                container = c,
                rel = e.arguments?.getString("path").orEmpty(),
                onBack = { nav.popBackStack() },
                onEdit = { nav.navigate("note?path=${enc(it)}") },
            )
        }
        composable("note?path={path}", arguments = pathArg) { e ->
            NoteEditor(c, e.arguments?.getString("path").orEmpty(), onBack = { nav.popBackStack() })
        }
        composable("checklist?path={path}", arguments = pathArg) { e ->
            CaveChecklistScreen(
                container = c,
                rel = e.arguments?.getString("path").orEmpty(),
                onBack = { nav.popBackStack() },
                onContacts = { nav.navigate("contacts") },
                onStart = startCaveMode,
            )
        }
        composable("contacts") { ContactsScreen(c, onBack = { nav.popBackStack() }) }
        composable("summary") {
            TripSummaryScreen(
                container = c,
                onOpenNote = { nav.navigate("view?path=${enc(it)}") },
                onDone = { rel ->
                    nav.navigate("lib?path=") { popUpTo(0) }
                    if (rel.isNotEmpty() && c.library.exists(rel)) {
                        // Open the trip folder with its parents on the back stack.
                        val parts = rel.split('/')
                        for (i in parts.indices) nav.openFolder(parts.take(i + 1).joinToString("/"))
                    }
                },
            )
        }
    }
}
