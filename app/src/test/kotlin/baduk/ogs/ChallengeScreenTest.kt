package baduk.ogs

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.core.graphics.createBitmap
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import baduk.ogs.FakeAccountSite.FakeChallenge
import baduk.ogs.FakeAccountSite.FakeGame
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** How a game begins, as the user sees it; saves some pictures in app/build/screenshots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class ChallengeScreenTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val site = FakeAccountSite()
    private val players = FakeSite()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun prepare() {
        for (name in listOf("account", "turns", "newGame")) {
            application.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
        isListOpen = false
        ogs = players.ogs
        for ((id, name) in listOf(8 to "Rival", 7 to "Me")) {
            players.answers["players/?username=$name"] = { """{"results": [{"id": $id, "username": "$name"}]}""" }
        }
        site.signIn(application)
    }

    @After
    fun close() {
        scenario?.close()
    }

    /** With the list read. */
    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor("Me")
        settle()
    }

    private fun isThere(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun waitFor(text: String) = rule.waitUntil(5_000) { isThere(text) }

    private fun waitForNo(text: String) = rule.waitUntil(5_000) { !isThere(text) }

    /** Until nothing more is asked to the site. */
    private fun settle() {
        var count = -1
        rule.waitUntil(5_000) {
            val old = count
            Thread.sleep(40)
            rule.waitForIdle()
            count = site.requests.size
            count == old
        }
    }

    private fun touch(text: String) = rule.onAllNodesWithText(text).onLast().performClick()

    /** In the long screen of a new game. */
    private fun choose(text: String) = rule.onNodeWithText(text).performScrollTo().performClick()

    private fun screenshot(name: String) {
        val file = File("build/screenshots/$name.png").apply { parentFile?.mkdirs() }
        rule.waitForIdle()
        val dialog = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }
        val image = if (dialog == null) rule.onRoot().captureToImage().asAndroidBitmap() else {
            val view = dialog.window!!.decorView
            createBitmap(view.width, view.height).also { view.draw(Canvas(it)) }
        }
        file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun sent() = JSONObject(site.requests.last { it.method == "POST" }.body!!)

    @Test
    fun explainsHowToBegin() {
        launch()
        waitFor("No correspondence games in progress")
        rule.onNodeWithText("To begin, tap “New game”", substring = true).assertIsDisplayed()
        rule.onNodeWithText("New game").assertIsDisplayed()
        rule.onNodeWithText("Open challenges").assertIsDisplayed()
        screenshot("begin")
        // Also under many games.
        repeat(12) { site.games += FakeGame(it + 1L, "Rival $it") }
        rule.onNodeWithContentDescription("Reload").performClick()
        waitFor("Rival 1")
        rule.onNodeWithText("New game").assertIsDisplayed()
        assertFalse(isThere("To begin"))
    }

    @Test
    fun publishesAChallenge() {
        launch()
        touch("New game")
        rule.onNodeWithText("3 days at the start, each move adds 1 day, at most 7 days").assertIsDisplayed()
        rule.onNodeWithText("Friendly").assertIsSelected()
        val isRadio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        assertEquals(2 + 3 + 4 + 2 + 3 + 2, rule.onAllNodes(isRadio).fetchSemanticsNodes().size)
        screenshot("new-game")
        choose("9×9")
        choose("2 days")
        choose("White")
        choose("Chinese rules")
        rule.onNodeWithText("6 days at the start, each move adds 2 days, at most 14 days").assertExists()
        scenario!!.recreate()
        rule.onNodeWithText("9×9").assertIsSelected()
        touch("Publish the challenge")

        waitFor("Open to anyone")
        rule.onNodeWithText("Waiting for an opponent").assertIsDisplayed()
        rule.onNodeWithText("9×9 · Friendly · You play White").assertExists()
        settle()
        screenshot("waiting")
        assertEquals(listOf("POST /api/v1/challenges/"), site.posts())
        assertEquals("white", sent().getString("challenger_color"))
        assertEquals("chinese", sent().getJSONObject("game").getString("rules"))
        assertFalse("To begin" in rule.onAllNodes(isRoot()).fetchSemanticsNodes().toString())

        // The next time the choices are the same.
        scenario!!.close()
        launch()
        touch("New game")
        for (text in listOf("Anyone", "9×9", "2 days", "White", "Chinese rules")) rule.onNodeWithText(text).assertIsSelected()
        // In a ranked game OGS decides more.
        choose("Ranked")
        rule.onNodeWithText("It changes your rank. OGS decides the colors and the handicap.").assertExists()
        rule.onNodeWithText("Your color").assertDoesNotExist()
    }

    @Test
    fun challengesAPlayer() {
        launch()
        touch("New game")
        touch("A player")
        rule.onNodeWithText("Send the challenge").assertIsNotEnabled()
        rule.onNodeWithText("OGS username").performTextInput("Nobody")
        players.answers["players/?username=Nobody"] = { """{"results": []}""" }
        players.answers["players/?username__istartswith=Nobody"] = { """{"results": []}""" }
        touch("Send the challenge")
        waitFor("There is no player with this name on OGS.")
        screenshot("nobody")
        assertEquals(emptyList<String>(), site.posts())

        fun rename(name: String) = scenario!!.onActivity {
            ViewModelProvider(it)[AccountViewModel::class.java].writeOpponent(name)
        }
        rename("Me")
        touch("Send the challenge")
        waitFor("You cannot challenge yourself.")
        assertEquals(emptyList<String>(), site.posts())
        rename(" Rival ")
        scenario!!.recreate()
        touch("Send the challenge")
        waitFor("Waiting for an opponent")
        rule.onNodeWithText("Rival").assertIsDisplayed()
        assertEquals(listOf("POST /api/v1/players/8/challenge/"), site.posts())
    }

    @Test
    fun aLostAnswerIsNotSentAgain() {
        launch()
        touch("New game")
        // It arrived, but the answer did not.
        site.surprises["POST /api"] = { site.add(site.requests.last()); throw OgsException(Problem.NO_ANSWER) }
        touch("Publish the challenge")
        waitFor("Open to anyone")
        settle()
        assertFalse(isThere("OGS did not"))
        assertEquals(1, site.posts().size)

        // It did not arrive: the one of before does not count.
        touch("New game")
        site.surprises["POST /api"] = { throw OgsException(Problem.NO_ANSWER) }
        touch("Publish the challenge")
        waitFor("OGS did not receive the request. Try again.")
        rule.onNodeWithText("Publish the challenge").assertIsEnabled()

        // Nobody knows: the list can be read again.
        site.surprises["GET /api"] = { throw OgsException(Problem.NO_CONNECTION) }
        touch("Publish the challenge")
        waitFor("OGS did not answer. Reload to see what happened.")
        rule.onNodeWithContentDescription("Reload").assertIsDisplayed()
        assertEquals(3, site.posts().size)
    }

    @Test
    fun acceptedAtOnceAfterALostAnswer() {
        launch()
        touch("New game")
        site.surprises["POST /api"] = { site.games += FakeGame(77, "Quick"); throw OgsException(Problem.NO_ANSWER) }
        touch("Publish the challenge")
        waitFor("Quick")
        assertFalse(isThere("OGS did not"))
    }

    @Test
    fun saysWhyTheSiteRefuses() {
        launch()
        touch("New game")
        for (error in listOf(site.error(400, "Too many challenges"), site.error(500))) {
            site.surprises["POST /api"] = { throw error }
            touch("Publish the challenge")
            waitFor(error.details!!)
            rule.onNodeWithText("OGS did not accept the request.").assertIsDisplayed()
        }
        screenshot("refused")
        touch("Open on online-go.com")
        scenario!!.onActivity { assertEquals("https://online-go.com/play", shadowOf(it).nextStartedActivity.dataString) }
        // Another problem has nothing to do with the site.
        site.surprises["POST /api"] = { throw OgsException(Problem.NO_CONNECTION) }
        touch("Publish the challenge")
        waitFor("No connection to OGS")
        rule.onNodeWithText("Open on online-go.com").assertDoesNotExist()
        rule.onNodeWithContentDescription("Back").performClick()
        waitFor("No correspondence games in progress")
        assertFalse(isThere("No connection"))
    }

    @Test
    fun sendsAChallengeOnlyOnce() {
        launch()
        touch("New game")
        val sending = CountDownLatch(1)
        site.surprises["POST /api"] = { sending.await(5, TimeUnit.SECONDS) }
        touch("Publish the challenge")
        rule.onNodeWithText("Sending…").assertIsDisplayed()
        rule.onNodeWithText("Publish the challenge").assertIsNotEnabled()
        scenario!!.recreate()
        rule.onNodeWithText("Publish the challenge").assertIsNotEnabled()
        sending.countDown()
        waitFor("Open to anyone")
        assertEquals(1, site.posts().size)
    }

    @Test
    fun withdrawsOnlyAfterAsking() {
        site.challenges += FakeChallenge(1, "Me")
        site.challenges += FakeChallenge(1, "Me", isDirect = true, challenged = 8L to "Ada")
        launch()
        waitFor("Open to anyone")
        rule.onNodeWithText("Ada").assertIsDisplayed()
        rule.onAllNodesWithText("Withdraw")[0].performClick()
        rule.onNodeWithText("Do you want to withdraw this challenge?").assertIsDisplayed()
        screenshot("withdraw")
        touch("Cancel")
        assertEquals(emptyList<String>(), site.deletes())
        rule.onAllNodesWithText("Withdraw")[0].performClick()
        touch("Withdraw")
        waitForNo("Open to anyone")
        settle()
        rule.onNodeWithText("Ada").assertIsDisplayed()
        assertEquals(listOf("DELETE /api/v1/challenges/1/"), site.deletes())

        // In the meantime Ada accepted it.
        site.accept(site.challenges.single())
        touch("Withdraw")
        touch("Withdraw")
        waitFor("Your turn")
        settle()
        assertEquals("DELETE /api/v1/me/challenges/1/", site.deletes().last())
        assertFalse(isThere("OGS did not"))
    }

    @Test
    fun saysWhenAChallengeCannotBeWithdrawn() {
        site.challenges += FakeChallenge(1, "Me")
        launch()
        waitFor("Open to anyone")
        site.surprises["DELETE /api"] = { throw OgsException(Problem.NO_ANSWER) }
        touch("Withdraw")
        touch("Withdraw")
        waitFor("OGS did not receive the request. Try again.")
        rule.onNodeWithText("Open to anyone").assertIsDisplayed()
        assertEquals(1, site.deletes().size)
    }

    private fun someChallenges() {
        site.challenges += FakeChallenge(1, "Ada", color = "black", edit = {
            put("komi", 6.5).put("private", true).put("disable_analysis", true).put("handicap", 2)
        })
        site.challenges += FakeChallenge(2, "A player with a name much longer than the screen", body = NewGame(9, isRanked = true).json())
        site.challenges += FakeChallenge(3, "Strong", ranks = 30..40)
        site.challenges += FakeChallenge(4, "Me")
        site.challenges += FakeChallenge(5, "Live", edit = { put("time_control_parameters", """{"speed": "live"}""") })
        site.challenges += FakeChallenge(6, "Bo", ranking = 31.0, edit = {
            put("time_control_parameters", """{"system": "simple", "speed": "correspondence", "per_move": 172800}""")
        })
        site.strangeRows.addAll(listOf(JSONObject(), JSONArray(), "text", JSONObject.NULL, JSONObject("""{"id": 9, "challenger": "Odd", "game": 4}""")))
    }

    private fun NewGame(size: Int, isRanked: Boolean) = NewGame(isOpen = true, size = size, isRanked = isRanked)

    @Test
    fun acceptsAnOpenChallenge() {
        someChallenges()
        launch()
        waitFor("Waiting for an opponent")
        touch("Open challenges")
        waitFor("Ada · 10 kyu")
        settle()
        for (text in listOf("Strong", "Live", "Odd", "Open to anyone")) assertFalse(text, isThere(text))
        rule.onNodeWithText("19×19 · Friendly · You play White · Handicap: 2").assertExists()
        rule.onNodeWithText("9×9 · Ranked").assertExists()
        rule.onNodeWithText("2 days for each move").assertExists()
        screenshot("open-challenges")
        rule.onNodeWithText("Ada · 10 kyu").performClick()
        for (text in listOf("Komi: 6.5", "Private game", "Analysis is turned off during the game", "The clock stops at weekends", "Japanese rules")) {
            rule.onNodeWithText(text).assertIsDisplayed()
        }
        screenshot("challenge")
        scenario!!.recreate()
        rule.onNodeWithText("The game starts at once. If you leave it, you lose it.").assertIsDisplayed()
        assertEquals(emptyList<String>(), site.posts())
        touch("Accept and play")
        waitFor("Komi: 6.5")
        waitFor("Touch a point")
        assertEquals(listOf("POST /api/v1/challenges/1/accept/"), site.posts())
        assertEquals("GET /api/v1/games/1001/state/", site.asked().last())
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Ada").assertIsDisplayed()
    }

    @Test
    fun saysWhenAChallengeIsTaken() {
        site.challenges += listOf(FakeChallenge(1, "Ada"), FakeChallenge(2, "Bo"))
        launch()
        touch("Open challenges")
        waitFor("Ada")
        site.challenges.removeAt(0)
        rule.onNodeWithText("Ada · 10 kyu").performClick()
        touch("Accept and play")
        waitFor("This challenge is no longer there")
        assertFalse(isThere("Ada"))
        rule.onNodeWithText("Bo · 10 kyu").assertIsDisplayed()

        // Not taken, but not for the user.
        site.surprises["POST /api"] = { throw site.error(403, "Rank") }
        rule.onNodeWithText("Bo · 10 kyu").performClick()
        touch("Accept and play")
        waitFor("OGS did not accept the request.")
        rule.onNodeWithText("Open on online-go.com").assertIsDisplayed()

        // The answer is lost, but the game began.
        site.surprises["POST /api"] = { site.accept(site.challenges.single()); throw OgsException(Problem.NO_ANSWER) }
        rule.onNodeWithText("Bo · 10 kyu").performClick()
        touch("Accept and play")
        waitFor("Komi: 6.5")
        assertEquals(3, site.posts().size)
    }

    @Test
    fun saysWhenThereAreNoOpenChallenges() {
        launch()
        touch("Open challenges")
        waitFor("There are no open challenges for you now.")
        screenshot("no-challenges")
        touch("New game")
        rule.onNodeWithText("Publish the challenge").assertIsDisplayed()
        rule.onNodeWithContentDescription("Back").performClick()
        waitFor("No correspondence games in progress")
    }

    @Test
    fun answersToAReceivedChallenge() {
        site.challenges += listOf(FakeChallenge(1, "Ada", isDirect = true), FakeChallenge(2, "Bo", isDirect = true))
        launch()
        waitFor("Challenges received")
        screenshot("received")
        rule.onNode(hasText("Ada · 10 kyu") and hasClickAction()).performClick()
        touch("Decline")
        waitForNo("Ada")
        settle()
        assertEquals(listOf("DELETE /api/v1/me/challenges/1/"), site.deletes())
        rule.onNodeWithText("Bo · 10 kyu").performClick()
        touch("Accept and play")
        waitFor("Touch a point")
        assertEquals(listOf("POST /api/v1/me/challenges/2/accept/"), site.posts())
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Challenges received").assertDoesNotExist()
    }

    @Test
    fun theGamesAreThereEvenWithoutTheChallenges() {
        site.games += FakeGame(1, "Rival")
        site.surprises["GET /api/v1/me/challenges/"] = { throw site.error(500) }
        launch()
        waitFor("Rival")
        rule.onNodeWithText("HTTP 500").assertIsDisplayed()
        rule.onNodeWithText("New game").assertIsEnabled()
    }

    @Test
    fun strangeRowsAreLeftOut() {
        site.strangeRows.addAll(listOf(JSONObject(), JSONArray(), "text", JSONObject("""{"id": 9, "challenger": "Odd", "game": 4}""")))
        site.strangeRows += JSONObject("""{"id": 10, "challenger": 7, "challenged": 8, "game": 4}""")
        launch()
        waitFor("Waiting for an opponent")
        assertFalse(isThere("Odd"))
        assertTrue(rule.onAllNodesWithText("Withdraw").fetchSemanticsNodes().size == 2)
    }

    @Test
    @Config(qualifiers = "de-w360dp-h640dp-night-xhdpi")
    fun looksGoodInTheDark() {
        someChallenges()
        site.challenges += FakeChallenge(1, "Cy", isDirect = true)
        launch()
        waitFor("Cy")
        screenshot("received-dark-german")
        touch("Offene Herausforderungen")
        waitFor("Ada")
        screenshot("open-challenges-dark-german")
        rule.onNodeWithText("Ada · 10. Kyu").performClick()
        screenshot("challenge-dark-german")
        rule.onNodeWithText("Annehmen und spielen").performScrollTo().assertIsDisplayed()
        touch("Abbrechen")
        rule.onNodeWithContentDescription("Zurück").performClick()
        touch("Neue Partie")
        screenshot("new-game-dark-german")
        rule.onNodeWithText("Herausforderung veröffentlichen").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun fitsAPhoneOnItsSide() {
        site.challenges += FakeChallenge(1, "Ada")
        launch()
        rule.onNodeWithText("New game").assertIsDisplayed()
        screenshot("begin-landscape")
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Sign out"))
        touch("Open challenges")
        waitFor("Ada")
        rule.onNodeWithText("Ada · 10 kyu").performClick()
        rule.onNodeWithText("Accept and play").performScrollTo().assertIsDisplayed()
        touch("Cancel")
        rule.onNodeWithContentDescription("Back").performClick()
        touch("New game")
        choose("Chinese rules")
        rule.onNodeWithText("Publish the challenge").assertIsDisplayed()
        screenshot("new-game-landscape")
    }

    @Test
    @Config(qualifiers = "ja-w411dp-h891dp-xhdpi")
    fun speaksJapanese() {
        launch()
        waitFor("進行中の通信対局はありません")
        touch("新しい対局")
        rule.onNodeWithText("最初は3 日、1手ごとに1 日追加、最大7 日").assertExists()
        screenshot("new-game-japanese")
    }
}
