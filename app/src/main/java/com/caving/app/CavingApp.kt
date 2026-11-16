package com.caving.app

import android.app.Application
import android.content.Context
import com.caving.app.comms.PhoneContacts
import com.caving.app.comms.RadioStatus
import com.caving.app.comms.SmsSender
import com.caving.app.data.Prefs
import com.caving.app.library.ImportManager
import com.caving.app.library.LibraryRepository
import com.caving.app.trip.PhotoImporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

class AppContainer(context: Context) {
    /** For work that must outlive a screen (e.g. saving a note when it is closed). */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val prefs = Prefs(context)
    val library = LibraryRepository(File(context.filesDir, "library"))
    val importer = ImportManager(context, library)
    val radio = RadioStatus(context)
    val sms = SmsSender(context)
    val contacts = PhoneContacts(context)
    val photos = PhotoImporter(context, library)

    init {
        val root = library.root
        val marker = File(context.filesDir, ".welcomed")
        if (!marker.exists()) {
            File(root, "Welcome.md").writeText(WELCOME)
            marker.createNewFile()
        }
    }

    private companion object {
        const val WELCOME = """# Welcome

**Before the trip**
1. Create a folder for the cave or trip (menu > New folder).
2. Import surveys, rigging topos and route descriptions (menu > Import files). Google Drive appears in the file picker when the Drive app is installed.
3. Open the folder and tap **Enter cave mode**.

**In cave mode**
- The app shows over the lock screen. Press power and you are straight back in, with no unlock needed. The rest of the phone stays locked.
- Camera opens the secure camera. Photos stay where the camera saves them until after the trip.
- Notes are saved automatically into the trip folder.
- Call & SMS: search any contact on the phone or type a number. Turn aeroplane mode off from Quick Settings when you need signal. Queued messages send automatically as soon as there is signal.
- Exiting cave mode needs the phone to be unlocked.
"""
    }
}

class CavingApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}

val Context.container: AppContainer get() = (applicationContext as CavingApp).container
