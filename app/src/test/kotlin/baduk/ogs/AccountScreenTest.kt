package baduk.ogs

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import baduk.ogs.FakeAccountSite.FakeGame
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The correspondence games as the user sees them; saves some pictures in app/build/screenshots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class AccountScreenTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val site = FakeAccountSite()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun prepare() {
        for (name in listOf("account", "turns")) application.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        isListOpen = false
    }

    @After
    fun close() {
        scenario?.close()
    }

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    /** What the browser does at the end of the sign-in. */
    private fun comeBack(answer: Uri): Intent? {
        val activity = Robolectric.buildActivity(SignInActivity::class.java, Intent(Intent.ACTION_VIEW, answer)).create().get()
        assertTrue(activity.isFinishing)
        return shadowOf(activity).nextStartedActivity
    }

    private fun waitFor(text: String) =
        rule.waitUntil(5_000) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    private fun screenshot(name: String) {
        val file = File("build/screenshots/$name.png").apply { parentFile?.mkdirs() }
        val image = rule.onRoot().captureToImage().asAndroidBitmap()
        file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun board() = rule.onNode(
        SemanticsMatcher("is the board") { node ->
            node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.any { it.startsWith("Board, ") }
        },
    )

    private fun tap(x: Int, y: Int, size: Int = 9) = board().performTouchInput {
        val cell = width / (size + 0.8f)
        click(Offset((x + 1.3f) * cell, (y + 0.5f) * cell))
    }

    private fun points(vararg names: String) = names.map { Point(it[0] - 'a', it[1] - 'a') }.toMutableList<Point?>()

    private fun someGames() {
        site.games += FakeGame(1, "Waiting", moves = points("cc"), hoursLeft = 1)
        site.games += FakeGame(2, "Later", hoursLeft = 90, size = 19)
        site.games += FakeGame(3, "Sooner", isBlack = false, hoursLeft = 5, moves = points("cc", "gg", "cg"), isPaused = true)
        site.games += FakeGame(4, "A player with a name much longer than the screen of the phone", phase = "stone removal", size = 13)
    }

    /** Opens the only game. */
    private fun openGame(game: FakeGame) {
        site.signIn(application)
        site.games += game
        launch()
        waitFor(game.opponent)
        rule.onNodeWithText(game.opponent).performClick()
        waitFor("Komi: 6.5")
    }

    @Test
    fun signsInWithTheBrowser() {
        someGames()
        launch()
        screenshot("sign-in")
        rule.onNodeWithText("Licenses").assertIsDisplayed()
        rule.onNodeWithText("Sign in with OGS").performClick()
        lateinit var page: Intent
        scenario!!.onActivity { page = shadowOf(it).nextStartedActivity }
        assertEquals(Intent.ACTION_VIEW, page.action)
        assertEquals("online-go.com", page.data!!.host)
        assertEquals(emptyList<String>(), site.asked())

        // Android closes the app while the browser is open.
        scenario!!.close()
        assertNull(comeBack(Uri.parse("gobo://baduk-ogs/callback?code=good&state=wrong")))
        val state = page.data!!.getQueryParameter("state")
        val main = comeBack(Uri.parse("gobo://baduk-ogs/callback?code=good&state=$state"))!!
        assertEquals(MainActivity::class.java.name, main.component!!.className)
        assertNull(main.data)
        launch()
        waitFor("Sooner")
        rule.onNodeWithText("Me").assertIsDisplayed()
    }

    @Test
    fun refusingShowsNoError() {
        launch()
        val state = Account(application).startSignIn().getQueryParameter("state")
        scenario!!.moveToState(Lifecycle.State.CREATED)
        comeBack(Uri.parse("gobo://baduk-ogs/callback?error=access_denied&state=$state"))
        scenario!!.moveToState(Lifecycle.State.RESUMED)
        waitFor("Sign in with OGS")
        rule.onNodeWithText("Could not sign in to OGS").assertDoesNotExist()
        assertEquals(emptyList<String>(), site.asked())
    }

    @Test
    fun withoutAnIdItCannotSignIn() {
        clientId = ""
        launch()
        rule.onNodeWithText("Sign in with OGS").assertIsNotEnabled()
        rule.onNodeWithText("This version of the app cannot sign in to OGS.").assertIsDisplayed()
    }

    @Test
    fun firstTheGamesWhereItIsMyTurn() {
        site.signIn(application)
        someGames()
        launch()
        waitFor("Sooner")
        screenshot("games")
        fun top(text: String) = rule.onNodeWithText(text, substring = true).fetchSemanticsNode().positionInRoot.y
        val order = listOf("Your turn", "Sooner", "Later", "Opponent's turn", "Waiting", "Removing the dead stones", "A player").map(::top)
        assertEquals(order.sorted(), order)
        // While paused the time stands at that of the last move.
        rule.onNodeWithText("9×9 · Time left: 6 hr, 0 min (paused)").assertIsDisplayed()
        rule.onNodeWithText("19×19 · Time left: 3 days, 18 hr").assertIsDisplayed()
        rule.onNodeWithText("13×13").assertIsDisplayed()

        site.games.removeAt(1)
        rule.onNodeWithContentDescription("Reload").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Later").fetchSemanticsNodes().isEmpty() }
        // Coming back reads them again, a rotation does not.
        val count = site.asked().size
        scenario!!.recreate()
        rule.waitForIdle()
        assertEquals(count, site.asked().size)
        site.games.removeAt(0)
        scenario!!.moveToState(Lifecycle.State.CREATED)
        scenario!!.moveToState(Lifecycle.State.RESUMED)
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Waiting").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun oneStrangeGameDoesNotHideTheOthers() {
        site.signIn(application)
        someGames()
        site.surprises["GET /api/v1/games/1/"] = { throw site.error(404) }
        launch()
        waitFor("Sooner")
        waitFor("HTTP 404")
        rule.onNodeWithText("Waiting").assertDoesNotExist()
    }

    @Test
    fun signsOut() {
        site.signIn(application)
        launch()
        waitFor("No correspondence games in progress")
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Sign out"))
        rule.onNodeWithText("Sign out").performClick()
        waitFor("Sign in with OGS")
        rule.waitUntil(5_000) { site.asked().last() == "POST /oauth2/revoke_token/" }
        assertFalse(Account(application).isSignedIn)
    }

    @Test
    fun saysWhenTheSignInIsNoLongerGood() {
        site.signIn(application)
        site.accessToken = "revoked"
        site.refreshToken = "revoked"
        launch()
        waitFor("OGS no longer accepts this sign-in. Sign in again.")
        rule.onNodeWithText("Sign in with OGS").assertIsEnabled()
    }

    @Test
    fun playsAMove() {
        val game = FakeGame(1, "Rival", moves = points("cc", "gg"))
        openGame(game)
        rule.onNodeWithText("Your turn").assertIsDisplayed()
        rule.onNodeWithText("Touch a point").assertIsNotEnabled()
        tap(6, 6) // A stone is there.
        rule.onNodeWithText("Touch a point").assertIsNotEnabled()
        tap(4, 4)
        tap(2, 6)
        rule.onNodeWithText("Play here · C3").assertIsEnabled()
        val description = board().fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
        assertEquals("Board, 9 by 9. Last move: G3. Chosen point: C3", description)
        screenshot("chosen")
        // Nothing is sent by touching, nor by turning the phone.
        scenario!!.recreate()
        rule.onNodeWithText("Play here · C3").assertIsEnabled()
        assertEquals(emptyList<String>(), site.posts())

        rule.onNodeWithText("Play here · C3").performClick()
        waitFor("Opponent's turn")
        waitFor("Last move: C3")
        assertEquals(listOf("POST /api/v1/games/1/move/"), site.posts())
        assertEquals(Point(2, 6), game.moves.last())
        rule.onNodeWithText("Pass").assertDoesNotExist()
        tap(4, 4)
        rule.onNodeWithText("Play here", substring = true).assertDoesNotExist()
        // The list knows it too.
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Opponent's turn").assertIsDisplayed()
        rule.onNodeWithText("Your turn").assertDoesNotExist()
    }

    @Test
    fun passesOnlyAfterAsking() {
        val game = FakeGame(1, "Rival")
        openGame(game)
        rule.onNodeWithText("Pass").performClick()
        rule.onNodeWithText("Do you want to pass?").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()
        assertEquals(emptyList<String>(), site.posts())
        rule.onNodeWithText("Pass").performClick()
        rule.onAllNodesWithText("Pass").onLast().performClick()
        waitFor("Last move: Pass")
        assertEquals(listOf("POST /api/v1/games/1/pass/"), site.posts())
        assertEquals(listOf(null), game.moves)
    }

    @Test
    fun aLostAnswerIsNotAskedAgain() {
        val game = FakeGame(1, "Rival")
        openGame(game)
        // It arrived, but the answer did not.
        site.surprises["POST /api"] = { game.moves += Point(4, 4); throw OgsException(Problem.NO_ANSWER) }
        tap(4, 4)
        rule.onNodeWithText("Play here · E5").performClick()
        waitFor("Last move: E5")
        rule.onNodeWithText("OGS did not", substring = true).assertDoesNotExist()
        assertEquals(1, site.posts().size)

        // It did not arrive.
        game.moves += Point(0, 0)
        rule.onNodeWithContentDescription("Reload").performClick()
        waitFor("Your turn")
        site.surprises["POST /api"] = { throw site.error(502) }
        tap(5, 5)
        rule.onNodeWithText("Play here · F4").performClick()
        waitFor("OGS did not receive the move. Try again.")
        rule.onNodeWithText("Play here · F4").assertIsEnabled()
        assertEquals(2, site.posts().size)

        // Nobody knows: first the game must be read again.
        site.surprises["POST /api"] = { throw OgsException(Problem.NO_ANSWER) }
        site.surprises["GET /api"] = { throw OgsException(Problem.NO_CONNECTION) }
        rule.onNodeWithText("Play here · F4").performClick()
        waitFor("OGS did not answer. Reload to see what happened.")
        rule.onNodeWithText("Play here · F4").assertIsNotEnabled()
        rule.onNodeWithText("Pass").assertIsNotEnabled()
        screenshot("no-answer")
        site.surprises.clear()
        rule.onNodeWithContentDescription("Reload").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithText("OGS did not", substring = true).fetchSemanticsNodes().isEmpty() }
        waitFor("Play here · F4")
        rule.waitUntil(5_000) { site.asked().last().endsWith("/state/") }
        rule.waitForIdle()
        assertEquals(3, site.posts().size)
    }

    @Test
    fun saysWhyAMoveIsNotAccepted() {
        val game = FakeGame(1, "Rival")
        openGame(game)
        site.surprises["POST /api"] = { throw site.error(429) }
        tap(4, 4)
        rule.onNodeWithText("Play here · E5").performClick()
        waitFor("OGS is receiving too many requests. Try again later.")
        rule.onNodeWithText("Play here · E5").assertIsEnabled()

        // Played in the meantime on the site.
        site.surprises.clear()
        game.moves += Point(1, 1)
        rule.onNodeWithText("Play here · E5").performClick()
        waitFor("OGS did not accept the move.")
        rule.onNodeWithText("HTTP 400 Not your turn").assertExists()
        waitFor("Opponent's turn")
        assertEquals(listOf<Point?>(Point(1, 1)), game.moves)
    }

    @Test
    fun sendsAMoveOnlyOnce() {
        openGame(FakeGame(1, "Rival"))
        val sending = CountDownLatch(1)
        site.surprises["POST /api"] = { sending.await(5, TimeUnit.SECONDS) }
        tap(4, 4)
        rule.onNodeWithText("Play here · E5").performClick()
        rule.onNodeWithText("Sending…").assertIsDisplayed()
        rule.onNodeWithText("Play here · E5").assertIsNotEnabled()
        rule.onNodeWithText("Pass").assertIsNotEnabled()
        scenario!!.recreate()
        rule.onNodeWithText("Play here · E5").assertIsNotEnabled()
        sending.countDown()
        waitFor("Opponent's turn")
        assertEquals(1, site.posts().size)
    }

    @Test
    fun looksAtTheEarlierMoves() {
        // White captures the corner.
        openGame(FakeGame(1, "Rival", moves = points("aa", "ba", "ee", "ab")))
        rule.onNodeWithText("Captures: 1").assertExists()
        rule.onNodeWithText("Move 4 of 4", substring = true).assertIsDisplayed()
        rule.onNodeWithContentDescription("Next move").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Previous move").performClick()
        rule.onNodeWithText("Move 3 of 4\nLast move: E5").assertIsDisplayed()
        rule.onNodeWithText("Captures: 1").assertDoesNotExist()
        // A move is played only on the present board.
        tap(7, 7)
        rule.onNodeWithText("Touch a point").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Next move").performClick()
        tap(7, 7)
        rule.onNodeWithText("Play here · H2").assertIsEnabled()
    }

    @Test
    fun finishesTheCountOnTheSite() {
        openGame(FakeGame(1, "Rival", moves = points("cc", "gg"), phase = "stone removal"))
        rule.onNodeWithText("agree on the dead stones", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Pass").assertDoesNotExist()
        tap(4, 4)
        rule.onNodeWithText("Play here", substring = true).assertDoesNotExist()
        screenshot("stone-removal")
        rule.onNodeWithText("Open on online-go.com").performClick()
        scenario!!.onActivity { assertEquals("https://online-go.com/game/1", shadowOf(it).nextStartedActivity.dataString) }
    }

    @Test
    fun theGameCanEndWhileItIsOpen() {
        val game = FakeGame(1, "Rival")
        openGame(game)
        game.phase = "finished"
        rule.onNodeWithContentDescription("Reload").performClick()
        waitFor("Won by resignation")
        rule.onNodeWithContentDescription("Back").performClick()
        waitFor("No correspondence games in progress")
    }

    private val notifications = shadowOf(application.getSystemService(NotificationManager::class.java))
    private val watchJob get() = application.getSystemService(JobScheduler::class.java).getPendingJob(TURN_JOB)

    private fun touchTheSwitch() {
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Tell me when it is my turn"))
        rule.onNodeWithText("Tell me when it is my turn").performClick()
    }

    /** The user answers to Android. */
    private fun answerPermission(isGranted: Boolean) {
        if (isGranted) shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notifications.setNotificationsEnabled(isGranted)
        scenario!!.onActivity {
            val asked = shadowOf(it).lastRequestedPermission
            assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), asked.requestedPermissions.toList())
            val result = if (isGranted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
            it.onRequestPermissionsResult(asked.requestCode, asked.requestedPermissions, intArrayOf(result))
        }
    }

    @Test
    fun tellsTheTurnsOnlyIfAskedTo() {
        site.signIn(application)
        site.games += FakeGame(1, "Rival")
        launch()
        waitFor("Rival")
        assertNull(watchJob)
        touchTheSwitch()
        answerPermission(isGranted = true)
        rule.onNodeWithText("Tell me when it is my turn").assertIsOn()
        screenshot("watching")
        assertNotNull(watchJob)

        // The game is already on the screen, and while the list is open nothing is asked.
        val count = site.asked().size
        TurnWatch(application).check()
        assertEquals(count, site.asked().size)
        scenario!!.moveToState(Lifecycle.State.CREATED)
        TurnWatch(application).check()
        // The games, and the challenges.
        assertEquals(count + 2, site.asked().size)
        assertEquals(0, notifications.size())

        scenario!!.moveToState(Lifecycle.State.RESUMED)
        rule.onNodeWithText("Tell me when it is my turn").performClick().assertIsOff()
        assertNull(watchJob)
    }

    @Test
    fun saysWhenThePhoneBlocksTheNotifications() {
        site.signIn(application)
        launch()
        waitFor("No correspondence games in progress")
        touchTheSwitch()
        answerPermission(isGranted = false)
        rule.onNodeWithText("Tell me when it is my turn").assertIsOff()
        rule.onNodeWithText("The notifications of this app are blocked in the settings of the phone.").assertIsDisplayed()
        assertNull(watchJob)
        screenshot("blocked")
        rule.onNodeWithText("Open the settings").performClick()
        scenario!!.onActivity { assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, shadowOf(it).nextStartedActivity.action) }

        // Allowed there, and later blocked again.
        fun comeBackWith(isEnabled: Boolean) {
            scenario!!.moveToState(Lifecycle.State.CREATED)
            notifications.setNotificationsEnabled(isEnabled)
            scenario!!.moveToState(Lifecycle.State.RESUMED)
            rule.waitForIdle()
        }
        comeBackWith(isEnabled = true)
        rule.onNodeWithText("Open the settings").assertDoesNotExist()
        touchTheSwitch()
        answerPermission(isGranted = true)
        rule.onNodeWithText("Tell me when it is my turn").assertIsOn()
        comeBackWith(isEnabled = false)
        rule.onNodeWithText("Open the settings").assertIsDisplayed()
    }

    @Test
    fun signingOutStopsTheNotifications() {
        site.signIn(application)
        TurnWatch(application).turnOn()
        launch()
        waitFor("No correspondence games in progress")
        assertNotNull(watchJob)
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Sign out"))
        rule.onNodeWithText("Sign out").performClick()
        waitFor("Sign in with OGS")
        assertNull(watchJob)
        assertFalse(TurnWatch(application).isOn)
    }

    @Test
    fun theNotificationOpensTheGame() {
        site.signIn(application)
        TurnWatch(application).turnOn()
        someGames()
        site.games.removeAll { it.id != 3L }
        TurnWatch(application).check()
        val notification = notifications.getNotification(TURN_NOTIFICATION)
        scenario = ActivityScenario.launch(shadowOf(notification.contentIntent).savedIntent)
        waitFor("Komi: 6.5")
        rule.waitUntil(5_000) { notifications.size() == 0 }
        rule.onNodeWithContentDescription("Back").performClick()
        waitFor("Sooner")

        // Of several games, the list; also when the app is already open.
        rule.onNodeWithText("Sooner").performClick()
        waitFor("Komi: 6.5")
        scenario!!.moveToState(Lifecycle.State.STARTED)
        scenario!!.onActivity {
            InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, openMain(application).putExtra(GAME_EXTRA, 0L))
        }
        scenario!!.moveToState(Lifecycle.State.RESUMED)
        waitFor("Time left: 6 hr, 0 min")
        rule.onNodeWithText("Komi: 6.5", substring = true).assertDoesNotExist()
    }

    private fun bigGame(id: Long, opponent: String) = FakeGame(
        id, opponent, size = 19, isBlack = false, hoursLeft = 30,
        moves = points("pd", "dp", "pp", "dd", "fq", "cn", "jp", "qf", "nc", "rd", "qh", "qc", "of", "cf", "qe"),
    )

    @Test
    @Config(qualifiers = "de-w360dp-h640dp-night-xhdpi")
    fun looksGoodInTheDark() {
        site.signIn(application)
        someGames()
        site.games += bigGame(9, "Ada")
        launch()
        waitFor("Ada")
        screenshot("games-dark-german")
        rule.onNodeWithText("Ada").performClick()
        waitFor("Komi: 6,5")
        rule.onNodeWithText("Punkt antippen").assertIsDisplayed()
        rule.onAllNodesWithText("Passen").onFirst().assertIsDisplayed()
        screenshot("game-dark-german")
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun fitsAPhoneOnItsSide() {
        openGame(bigGame(1, "Rival"))
        tap(10, 9, 19)
        rule.onNodeWithText("Play here · L10").assertIsDisplayed()
        screenshot("game-landscape")
    }

    @Test
    fun looksGoodInTheLight() {
        openGame(bigGame(1, "Rival"))
        screenshot("game")
    }
}
