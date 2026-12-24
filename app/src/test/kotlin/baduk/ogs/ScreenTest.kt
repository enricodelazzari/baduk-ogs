package baduk.ogs

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** What the user and Baduk see; saves some pictures in app/build/screenshots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class ScreenTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val site = FakeSite()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val settings get() = application.getSharedPreferences("player", Context.MODE_PRIVATE)

    @Before
    fun prepare() {
        ogs = site.ogs
        // It remembers the folders of the app, which here are new in each test.
        FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.let { (it[null] as MutableMap<*, *>).clear() }
        settings.edit().clear().commit()
    }

    @After
    fun close() {
        scenario?.close()
    }

    private fun rememberPlayer() {
        settings.edit().putLong("id", 7).putString("name", "Me").commit()
    }

    private fun pick(vararg inBaduk: Long) {
        val intent = Intent(PICK_GAMES).setClassName(application, MainActivity::class.java.name).putExtra("gameIds", inBaduk)
        scenario = ActivityScenario.launchActivityForResult(intent)
    }

    private fun waitFor(text: String) =
        rule.waitUntil(5_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun waitForTheAnswer() {
        lateinit var activity: Activity
        scenario!!.onActivity { activity = it }
        rule.waitUntil(5_000) {
            rule.waitForIdle()
            activity.isFinishing
        }
    }

    private fun screenshot(name: String) {
        val file = File("build/screenshots/$name.png").apply { parentFile?.mkdirs() }
        val image = rule.onRoot().captureToImage().asAndroidBitmap()
        file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun fourGames() = site.page(
        7, 1, false,
        gameJson(104, "Ada", ended = "2026-03-08T10:00:00.123456Z"),
        gameJson(103, "Bo", isBlack = false, isWon = false, outcome = "6.5 points", size = 9, ended = "2026-03-07T10:00:00Z"),
        gameJson(102, "A player with a name much longer than the screen", outcome = "Timeout", ended = "2026-03-06T10:00:00Z"),
        gameJson(101, "Dan", isWon = null, outcome = "Moderator Decision", size = 13, ended = "2026-03-05T10:00:00Z"),
    )

    @Test
    fun asksTheNameOnlyTheFirstTime() {
        site.answers["players/?username=Me"] = { """{"results": [{"id": 7, "username": "Me"}]}""" }
        fourGames()
        pick()
        rule.onNodeWithText("Show the games").assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextInput(" Me ")
        screenshot("name")
        rule.onNodeWithText("Show the games").performClick()
        waitFor("Ada")
        rule.onNodeWithText("Me").assertIsDisplayed()
        scenario!!.close()

        pick()
        waitFor("Ada")
        assertEquals(1, site.requests.count { "username" in it })
    }

    @Test
    fun saysWhyThePlayerIsNotFound() {
        site.answers["players/?username=Nobody"] = { """{"results": []}""" }
        site.answers["players/?username__istartswith=Nobody"] = { """{"results": []}""" }
        site.answers["players/?username=Me"] = { throw OgsException(Problem.NO_CONNECTION, "Timeout") }
        pick()
        rule.onNode(hasSetTextAction()).performTextInput("Nobody")
        rule.onNodeWithText("Show the games").performClick()
        waitFor("There is no player with this name on OGS.")
        screenshot("no-player")
        rule.onNode(hasSetTextAction()).performTextReplacement("Me")
        rule.onNodeWithText("Show the games").performClick()
        waitFor("No connection to OGS")
    }

    @Test
    fun choosesAndImportsTheGames() {
        rememberPlayer()
        fourGames()
        listOf(104L, 103L, 101L).forEach(site::sgf)
        pick(102)
        waitFor("Ada")
        rule.onNodeWithText("Choose the games").assertIsNotEnabled()

        // The one Baduk has cannot be chosen.
        rule.onNode(hasText("Already in Baduk")).assertHasNoClickAction()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled))
        rule.onNodeWithText("Lost by 6.5 points").assertIsOff().performClick().assertIsOn()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("You played White")))
        rule.onNodeWithText("Import 1 game").assertIsEnabled()
        rule.onNodeWithText("Dan").performClick()
        rule.onNodeWithText("Dan").performClick().assertIsOff()
        rule.onNodeWithText("Dan").performClick()
        rule.onNodeWithText("Ada").performClick()
        screenshot("list")

        rule.onNodeWithText("Import 3 games").performClick()
        waitForTheAnswer()
        val result = scenario!!.result
        assertEquals(Activity.RESULT_OK, result.resultCode)
        val answer = result.resultData
        assertTrue(answer.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val uris = answer.clipData!!.let { clip -> (0 until clip.itemCount).map { clip.getItemAt(it).uri } }
        assertEquals(listOf("content"), uris.map { it.scheme }.distinct())
        assertEquals(listOf(SGF_TYPE), uris.map { application.contentResolver.getType(it) }.distinct())
        assertEquals(
            listOf(104L, 103L, 101L).map(site::sgfOf),
            uris.map { uri -> application.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() } },
        )
        assertArrayEquals(
            longArrayOf(1_772_964_000_123, 1_772_877_600_000, Instant.parse("2026-03-05T10:00:00Z").toEpochMilli()),
            answer.getLongArrayExtra("endedAt"),
        )
    }

    @Test
    fun keepsTheChoiceAndTheFilesAfterAnError() {
        rememberPlayer()
        fourGames()
        site.sgf(104)
        site.answers["games/103/sgf/"] = { throw OgsException(Problem.TOO_MANY_REQUESTS, "HTTP 429") }
        pick()
        waitFor("Ada")
        rule.onNodeWithText("Bo").performClick()
        rule.onNodeWithText("Ada").performClick()
        rule.onNodeWithText("Import 2 games").performClick()
        waitFor("OGS is receiving too many requests. Try again later.")
        screenshot("error")
        assertEquals(1, site.requests.count { it == "games/103/sgf/" })

        // Rotation, or Android closing the app.
        scenario!!.recreate()
        waitFor("Import 2 games")
        site.sgf(103)
        rule.onNodeWithText("Import 2 games").performClick()
        waitForTheAnswer()
        assertEquals(2, scenario!!.result.resultData.clipData!!.itemCount)
        assertEquals(1, site.requests.count { it == "games/104/sgf/" })
    }

    @Test
    fun showsTheProgressAndThenForgetsOldFiles() {
        rememberPlayer()
        fourGames()
        site.sgf(104)
        val downloading = CountDownLatch(1)
        site.answers["games/103/sgf/"] = { downloading.await(5, TimeUnit.SECONDS); site.sgfOf(103) }
        pick()
        waitFor("Ada")
        rule.onNodeWithText("Bo").performClick()
        rule.onNodeWithText("Ada").performClick()
        rule.onNodeWithText("Import 2 games").performClick()
        waitFor("Games downloaded: 1 of 2")
        rule.onNodeWithText("Import 2 games").assertIsNotEnabled()
        rule.onNodeWithText("Dan").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Change player").assertIsNotEnabled()
        screenshot("progress")
        downloading.countDown()
        waitForTheAnswer()
        val folder = File(application.cacheDir, "games")
        assertEquals(setOf("103.sgf", "104.sgf"), folder.list()!!.toSet())

        pick()
        waitFor("Ada")
        assertTrue(folder.list().isNullOrEmpty())
    }

    @Test
    fun loadsTheOtherPagesAtTheEnd() {
        rememberPlayer()
        site.page(7, 1, true, *Array(50) { gameJson(200L - it, "First $it") })
        // The last game of the first page again, because another one ended in the meantime.
        site.page(7, 2, true, gameJson(151, "First 49"), gameJson(150, "Second", height = 9))
        site.answers["players/7/games/?page_size=50&ordering=-ended&ended__isnull=false&annulled=false&page=3"] = { "?" }
        pick()
        waitFor("First 0")
        assertEquals(1, site.requests.size)
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("First 49"))
        rule.waitUntil(5_000) { site.requests.size == 3 }
        rule.waitForIdle()
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Retry"))
        rule.onNodeWithText("OGS sent an answer that this app does not understand.").assertIsDisplayed()
        assertEquals(3, site.requests.size)

        site.page(7, 3, false, gameJson(149, "Third"))
        rule.onNodeWithText("Retry").performClick()
        rule.waitUntil(5_000) { site.requests.size == 4 }
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Retry").fetchSemanticsNodes().isEmpty() }
        // It may be just under the screen.
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Third"))
        rule.onAllNodesWithText("First 49").fetchSemanticsNodes().let { assertEquals(1, it.size) }
        assertEquals(4, site.requests.size)
    }

    @Test
    fun changesThePlayer() {
        rememberPlayer()
        fourGames()
        site.answers["players/?username=Other"] = { """{"results": [{"id": 9, "username": "Other"}]}""" }
        site.page(9, 1)
        pick()
        waitFor("Ada")
        rule.onNodeWithText("Ada").performClick()
        rule.onNodeWithContentDescription("Change player").performClick()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Import 1 game").assertIsEnabled()

        rule.onNodeWithContentDescription("Change player").performClick()
        rule.onNode(hasSetTextAction()).performTextReplacement("Other")
        rule.onNodeWithText("Show the games").performClick()
        waitFor("No finished games")
        rule.onNodeWithText("Choose the games").assertIsNotEnabled()
        assertEquals("Other", settings.getString("name", null))
    }

    @Test
    fun goingBackImportsNothing() {
        rememberPlayer()
        fourGames()
        pick()
        waitFor("Ada")
        rule.onNodeWithText("Ada").performClick()
        rule.onNodeWithContentDescription("Back").performClick()
        assertEquals(Activity.RESULT_CANCELED, scenario!!.result.resultCode)
    }

    @Test
    @Config(qualifiers = "de-w360dp-h640dp-night-xhdpi")
    fun looksGoodInTheDark() {
        rememberPlayer()
        fourGames()
        pick(102)
        waitFor("Ada")
        rule.onNodeWithText("Bo").performClick()
        rule.onNodeWithText("Ada").performClick()
        rule.onNodeWithText("2 Partien importieren").assertIsEnabled()
        screenshot("list-dark-german")
    }

    @Test
    @Config(qualifiers = "ja-w411dp-h891dp-xhdpi")
    fun speaksJapanese() {
        rememberPlayer()
        fourGames()
        pick()
        waitFor("中押し勝ち")
        screenshot("list-japanese")
    }

    @Test
    fun byItselfSaysWhatToDo() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.onNodeWithText("Open Baduk").assertDoesNotExist()
        rule.onNodeWithText("not installed", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Licenses").performClick()
        rule.onNodeWithText("MIT License").assertIsDisplayed()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Baduk OGS").assertIsDisplayed()
        assertEquals(emptyList<String>(), site.requests)
    }

    @Test
    fun byItselfOpensBaduk() {
        val baduk = ComponentName("io.github.enricodelazzari.baduk", "baduk.android.MainActivity")
        val packages = shadowOf(application.packageManager)
        packages.addOrUpdateActivity(
            ActivityInfo().apply {
                packageName = baduk.packageName
                name = baduk.className
                exported = true
            },
        )
        packages.addIntentFilterForActivity(baduk, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        scenario = ActivityScenario.launch(MainActivity::class.java)
        screenshot("home")
        rule.onNodeWithText("Open Baduk").performClick()
        scenario!!.onActivity { assertEquals(baduk, shadowOf(it).nextStartedActivity.component) }
    }
}
