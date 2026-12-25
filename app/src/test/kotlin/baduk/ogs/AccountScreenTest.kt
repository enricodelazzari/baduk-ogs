package baduk.ogs

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

val BADUK_ACTIVITY = ComponentName("io.github.enricodelazzari.baduk", "baduk.android.MainActivity")

/** An invented one; the older ones have no link with this app. */
fun installBaduk(context: Context, hasLink: Boolean = true) {
    val packages = shadowOf(context.packageManager)
    packages.addOrUpdateActivity(
        ActivityInfo().apply {
            packageName = BADUK_ACTIVITY.packageName
            name = BADUK_ACTIVITY.className
            exported = true
        },
    )
    val about = packages.getInternalMutablePackageInfo(BADUK_ACTIVITY.packageName).applicationInfo!!
    about.metaData = Bundle().apply { if (hasLink) putInt("baduk.ogs.link", 1) }
    packages.addIntentFilterForActivity(BADUK_ACTIVITY, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
}

/** The app opened by itself, or by Baduk to sign in. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class AccountScreenTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val site = FakeAccountSite()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun prepare() {
        for (name in listOf("account", "turns")) application.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        // It remembers the application, which here is new in each test.
        ViewModelProvider.AndroidViewModelFactory::class.java.getDeclaredField("_instance").apply { isAccessible = true }.set(null, null)
    }

    @After
    fun close() {
        scenario?.close()
    }

    private fun open() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    private fun waitFor(text: String) = rule.waitUntil(5_000) {
        rule.waitForIdle()
        rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun started(): Intent? = shadowOf(application).nextStartedActivity

    private fun screenshot(name: String) {
        val file = File("build/screenshots/$name.png").apply { parentFile?.mkdirs() }
        val image = rule.onRoot().captureToImage().asAndroidBitmap()
        file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** What the browser does at the end, for the page that was opened in it. */
    private fun answer(page: Uri, rest: String) {
        val callback = Uri.parse("gobo://baduk-ogs/callback?$rest&state=${page.getQueryParameter("state")}")
        Robolectric.buildActivity(SignInActivity::class.java, Intent(Intent.ACTION_VIEW, callback)).create()
    }

    @Test
    fun signsInAndOut() {
        installBaduk(application)
        open()
        screenshot("sign-in")
        rule.onNodeWithText("Sign in with OGS").performClick()
        val page = started()!!.data!!
        assertEquals("online-go.com", page.host)
        answer(page, "code=good")
        assertEquals(MainActivity::class.java.name, started()!!.component!!.className)
        scenario!!.recreate()
        waitFor("Signed in as Me")
        screenshot("account")
        // They did not come from there.
        assertNull(started())
        rule.onNodeWithText("Open Baduk to play").performClick()
        assertEquals(BADUK_ACTIVITY, started()!!.component)
        rule.onNodeWithText("Sign out").performScrollTo().performClick()
        rule.onNodeWithText("Sign in with OGS").assertIsDisplayed()
        assertFalse(Account(application).isSignedIn)
        rule.waitUntil(5_000) { site.asked().last() == "POST /oauth2/revoke_token/" }
    }

    @Test
    fun signsInForBaduk() {
        installBaduk(application)
        fun ask() = Robolectric.buildActivity(MainActivity::class.java, Intent(SIGN_IN)).create().get()
        // Only the browser is seen.
        assertTrue(ask().isFinishing)
        val page = started()!!.data!!
        answer(page, "code=good")
        assertEquals(MainActivity::class.java.name, started()!!.component!!.className)
        open()
        lateinit var back: Intent
        rule.waitUntil(5_000) {
            rule.waitForIdle()
            started()?.let { back = it } != null
        }
        assertEquals(BADUK_ACTIVITY, back.component)
        assertEquals(0L, back.getLongExtra("ogsGameId", -1))
        assertTrue(Account(application).isSignedIn)

        // There is nothing to do.
        assertTrue(ask().isFinishing)
        assertEquals(BADUK_ACTIVITY, started()!!.component)
    }

    @Test
    fun saysWhyItCannotSignIn() {
        installBaduk(application)
        val page = Account(application).startSignIn(isForBaduk = true)
        answer(page, "code=bad")
        while (started() != null) { /* What was opened until now. */ }
        open()
        waitFor("Could not sign in to OGS")
        screenshot("sign-in-failed")
        assertNull(started())
    }

    @Test
    fun saysWhenBadukIsMissingOrOld() {
        open()
        rule.onNodeWithText("Open Baduk to play").assertDoesNotExist()
        rule.onNodeWithText("not installed", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Licenses").performScrollTo().performClick()
        rule.onNodeWithText("MIT License").assertIsDisplayed()
        rule.onNodeWithContentDescription("Back").performClick()
        scenario!!.close()
        installBaduk(application, hasLink = false)
        open()
        rule.onNodeWithText("Open Baduk to play").assertDoesNotExist()
        rule.onNodeWithText("newer version of Baduk", substring = true).assertIsDisplayed()
        assertEquals(emptyList<String>(), site.asked())
    }

    @Test
    @Config(qualifiers = "+it-night")
    fun switchesTheNotifications() {
        installBaduk(application)
        site.signIn(application)
        shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        open()
        waitFor("Accesso fatto come Me")
        val switch = rule.onNodeWithText("Avvisami quando tocca a me").performScrollTo()
        switch.assertIsOff().performClick()
        rule.waitUntil(5_000) {
            rule.waitForIdle()
            TurnWatch(application).isOn
        }
        switch.assertIsOn()
        val chat = rule.onNodeWithText("Avvisami quando l'avversario mi scrive").performScrollTo()
        chat.assertIsOff().performClick()
        rule.waitUntil(5_000) {
            rule.waitForIdle()
            TurnWatch(application).isChatOn
        }
        chat.assertIsOn()
        screenshot("account-dark-it")
        switch.performClick().assertIsOff()
        assertFalse(TurnWatch(application).isOn)
        // It does not turn the other one off.
        chat.assertIsOn().performClick().assertIsOff()
        assertFalse(TurnWatch(application).isChatOn)
        shadowOf(application.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        switch.performClick()
        waitFor("Apri le impostazioni")
        switch.assertIsOff()
        screenshot("blocked")
    }
}
