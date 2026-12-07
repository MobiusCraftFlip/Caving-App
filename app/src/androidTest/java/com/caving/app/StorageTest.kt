package com.caving.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.caving.app.library.LibraryLocation
import com.caving.app.sync.CloudConfig
import com.caving.app.sync.CloudSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Where the library and settings live on a real device, and moving between storage areas. */
@RunWith(AndroidJUnit4::class)
class StorageTest {
    private val app = Fixtures.app

    @Test
    fun libraryIsInTheAppsSharedFolder() {
        val expected = File(app.getExternalFilesDir(null), "library").canonicalFile
        assertEquals(expected, Fixtures.repo.root.canonicalFile)
        assertTrue(expected.path, expected.path.endsWith("Android/data/${app.packageName}/files/library"))
    }

    @Test
    fun movesAPrivateLibraryToSharedStorage() {
        // Private and shared storage are different filesystems, so this tests the copy, not a rename.
        val from = File(app.filesDir, "move-test/library")
        val to = File(app.getExternalFilesDir(null), "move-test/library")
        try {
            Fixtures.writePng(File(from, "Caves/Example Pot/survey.png"), 400, 300)
            File(from, "Caves/Example Pot/.doctypes").writeText("survey\tsurvey.png\n")
            File(from, "Notes/trip.md").apply { parentFile!!.mkdirs() }.writeText("# Trip\n")
            val size = File(from, "Caves/Example Pot/survey.png").length()

            assertTrue(LibraryLocation.moveIfNeeded(from, to))
            assertFalse(from.exists())
            assertEquals(size, File(to, "Caves/Example Pot/survey.png").length())
            assertEquals("survey\tsurvey.png\n", File(to, "Caves/Example Pot/.doctypes").readText())
            assertEquals("# Trip\n", File(to, "Notes/trip.md").readText())
        } finally {
            File(app.filesDir, "move-test").deleteRecursively()
            File(app.getExternalFilesDir(null), "move-test").deleteRecursively()
        }
    }

    @Test
    fun importsCloudSettingsSentByTheManager() {
        val cloud = Fixtures.container.cloud
        val before = cloud.config()
        val sent = File(app.getExternalFilesDir(null), CloudSync.MANAGER_FILE)
        try {
            // The manager's format (Adb::write_app_file with serde's field names). Fake values.
            sent.writeText(
                """{"endpoint":"https://s3.example.invalid","region":"garage","bucket":"demo",""" +
                    """"prefix":"caves","access_key":"FAKEKEY","secret_key":"fake-secret"}"""
            )
            val cfg = cloud.config()
            assertEquals(
                CloudConfig("https://s3.example.invalid", "garage", "demo", "caves", "FAKEKEY", "fake-secret"),
                cfg,
            )
            assertFalse("the copy in shared storage is deleted", sent.exists())
            assertEquals("and the settings are kept privately", cfg, cloud.config())
        } finally {
            sent.delete()
            cloud.saveConfig(before)
        }
    }
}
