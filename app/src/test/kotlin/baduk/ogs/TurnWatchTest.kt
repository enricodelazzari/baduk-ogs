package baduk.ogs

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import baduk.ogs.FakeAccountSite.FakeChallenge
import baduk.ogs.FakeAccountSite.FakeGame
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TurnWatchTest {

    private val site = FakeAccountSite()
    private lateinit var live: FakeLive
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val jobs = context.getSystemService(JobScheduler::class.java)
    private val me = Player(7, "Me")

    /** As in a new process each time. */
    private val watch get() = TurnWatch(context)

    /** The title and the text, or null. */
    private val shown
        get() = shadowOf(manager).getNotification(TURN_NOTIFICATION)?.extras?.run {
            getString(Notification.EXTRA_TITLE) to getString(Notification.EXTRA_TEXT)
        }

    private val opponents = Point(0, 0)

    @Before
    fun prepare() {
        for (name in listOf("account", "turns")) context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        watchedGames = emptySet()
        live = FakeLive()
        site.signIn(context)
        watch.turnOn()
    }

    /** What a check asked to the site. */
    private fun check(): List<String> {
        site.requests.clear()
        watch.check()
        return site.asked()
    }

    /** Playing against me, with [moves] already made: with an even number it is my turn. */
    private fun game(id: Long, opponent: String, moves: Int = 1) =
        FakeGame(id, opponent, moves = (0 until moves).map { Point(it, 5) }.toMutableList()).also { site.games += it }

    private fun openList() = watch.seen(site.games.map { GameRecord(gameDataOf(it.detail())).game }, me, isAll = true)

    /** Swiped away, or seen by the user, without the app knowing. */
    private fun dismiss() = manager.cancel(TURN_NOTIFICATION)

    @Test
    fun looksAboutEveryHalfHour() {
        val job = jobs.getPendingJob(TURN_JOB)!!
        assertTrue(job.isPeriodic && job.isPersisted)
        assertEquals(30 * 60 * 1000L, job.intervalMillis)
        assertNotNull(job.requiredNetwork)
        // Without these Android refuses the job.
        val asked = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions!!
        assertTrue("android.permission.RECEIVE_BOOT_COMPLETED" in asked && "android.permission.ACCESS_NETWORK_STATE" in asked)

        // The period does not start again.
        watch.schedule(isSignedIn = true)
        assertSame(job, jobs.getPendingJob(TURN_JOB))
        watch.schedule(isSignedIn = false)
        assertNull(jobs.getPendingJob(TURN_JOB))
        watch.schedule(isSignedIn = true)
        assertNotNull(jobs.getPendingJob(TURN_JOB))
        watch.turnOff()
        assertNull(jobs.getPendingJob(TURN_JOB))
        watch.schedule(isSignedIn = true)
        assertNull(jobs.getPendingJob(TURN_JOB))
        assertEquals(emptyList<String>(), check())
    }

    @Test
    fun tellsEachTurnOnce() {
        val game = game(1, "Ada")
        check()
        assertNull(shown)
        game.moves += opponents
        check()
        assertEquals("Your turn against Ada" to null, shown)
        check()
        assertEquals("Your turn against Ada" to null, shown)

        // Swiped away, or lost because the phone restarted.
        dismiss()
        check()
        assertNull(shown)

        // The next turn.
        game.moves += listOf(Point(3, 3), Point(4, 4))
        openList()
        game.moves += listOf(Point(5, 3), Point(5, 4))
        // On the screen it was my turn, so it is not read again for a while.
        assertEquals(0, check().count { "/games/1/" in it })
        assertNull(shown)
    }

    @Test
    fun aMovePlayedInTheAppIsFollowedByTheNextTurn() {
        val game = game(1, "Ada", moves = 2)
        openList()
        check()
        assertNull(shown)
        game.moves += Point(3, 3)
        watch.seen(listOf(GameRecord(gameDataOf(game.detail())).game), me, isAll = false)
        game.moves += Point(4, 4)
        check()
        assertEquals("Your turn against Ada" to null, shown)
    }

    /** Baduk is showing it. */
    @Test
    fun saysNothingOfAWatchedGame() {
        val game = game(1, "Ada", moves = 2)
        watchedGames = setOf(1)
        check()
        watchedGames = emptySet()
        check()
        assertNull(shown)
        game.moves += listOf(Point(3, 3), Point(4, 4))
        dismiss()
        context.getSharedPreferences("turns", Context.MODE_PRIVATE).run { edit().putString("games", getString("games", "")!!.replace("\"isMine\":true", "\"isMine\":false")).commit() }
        check()
        assertEquals("Your turn against Ada" to null, shown)
    }

    @Test
    fun oneNotificationForSeveralGames() {
        val ada = game(1, "Ada", moves = 2)
        val bo = game(2, "Bo", moves = 2)
        game(3, "Cy")
        check()
        assertEquals("Your turn in 2 games" to "Ada, Bo", shown)
        assertEquals(1, shadowOf(manager).size())

        // Played on the site.
        ada.moves += Point(3, 3)
        check()
        assertEquals("Your turn against Bo" to null, shown)
        bo.moves += Point(3, 3)
        check()
        assertNull(shown)

        ada.moves += Point(4, 4)
        check()
        assertEquals("Your turn against Ada" to null, shown)
        site.games -= ada
        check()
        assertNull(shown)
    }

    private val shownChallenge
        get() = shadowOf(manager).getNotification(CHALLENGE_NOTIFICATION)?.extras?.run {
            getString(Notification.EXTRA_TITLE) to getString(Notification.EXTRA_TEXT)
        }

    @Test
    fun tellsEachChallengeOnce() {
        // Neither those of the user, nor those that this app cannot play.
        site.challenges += FakeChallenge(1, "Me", isDirect = true, challenged = 8L to "Ada")
        site.challenges += FakeChallenge(2, "Live", isDirect = true, edit = { put("time_control_parameters", """{"speed": "live"}""") })
        check()
        assertNull(shownChallenge)
        val ada = FakeChallenge(3, "Ada", isDirect = true).also { site.challenges += it }
        check()
        assertEquals("Ada challenges you" to "19×19 · Friendly", shownChallenge)
        manager.cancel(CHALLENGE_NOTIFICATION)
        check()
        assertNull(shownChallenge)
        site.challenges += FakeChallenge(4, "Bo", isDirect = true)
        check()
        assertEquals("Challenges received: 2" to "Ada, Bo", shownChallenge)

        // Withdrawn, or answered on the site.
        site.challenges.removeAll { !it.isMine }
        check()
        assertNull(shownChallenge)

        // Seen on the screen.
        site.challenges += ada
        watch.seenChallenges(listOf(parseChallenge(ada.json(), isDirect = true)!!))
        check()
        assertNull(shownChallenge)
        assertNull(shown)
        watch.turnOff()
        assertTrue(context.getSharedPreferences("turns", Context.MODE_PRIVATE).all.isEmpty())
    }

    @Test
    fun theChallengesDoNotHideTheTurns() {
        installBaduk(context)
        game(1, "Ada", moves = 2)
        site.challenges += FakeChallenge(3, "Bo", isDirect = true)
        site.surprises["GET /api/v1/me/challenges/"] = { throw site.error(500) }
        check()
        assertEquals("Your turn against Ada" to null, shown)
        assertNull(shownChallenge)
        site.surprises.clear()

        // Each notification opens its own thing.
        check()
        fun opened(id: Int) = shadowOf(shadowOf(manager).getNotification(id).contentIntent).savedIntent
        assertEquals(1L, opened(TURN_NOTIFICATION).getLongExtra("ogsGameId", -1))
        assertEquals(0L, opened(CHALLENGE_NOTIFICATION).getLongExtra("ogsGameId", -1))
        assertEquals(BADUK_ACTIVITY, opened(TURN_NOTIFICATION).component)
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        assertEquals(flags, opened(TURN_NOTIFICATION).flags and flags)
        // An older Baduk cannot show it.
        installBaduk(context, hasLink = false)
        site.games.single().moves += listOf(Point(5, 7), Point(5, 8))
        check()
        assertEquals(MainActivity::class.java.name, opened(TURN_NOTIFICATION).component!!.className)

        // After an error nothing else is asked.
        site.surprises["GET /api/v1/games/"] = { throw site.error(429) }
        assertEquals(0, check().count { "challenges" in it })
    }

    /** Somebody has accepted a challenge of the user, who plays first. */
    @Test
    fun tellsWhenAGameBegins() {
        val challenge = FakeChallenge(1, "Me", color = "black").also { site.challenges += it }
        check()
        assertNull(shown)
        site.accept(challenge)
        check()
        assertEquals("Your turn against Rival" to null, shown)
    }

    @Test
    fun saysWhenLittleTimeIsLeft() {
        val ada = game(1, "Ada", moves = 2)
        ada.hoursLeft = 5
        check()
        assertEquals("Your turn against Ada" to "Time left: 5 hr, 0 min", shown)
        game(2, "Bo", moves = 2)
        check()
        assertEquals("Your turn in 2 games" to "Ada (5 hr, 0 min), Bo", shown)
    }

    @Test
    fun onlySomethingNewMakesASound() {
        fun isQuiet() = shadowOf(manager).getNotification(TURN_NOTIFICATION).flags and Notification.FLAG_ONLY_ALERT_ONCE != 0
        game(1, "Ada", moves = 2)
        check()
        assertFalse(isQuiet())
        check()
        assertTrue(isQuiet())
        game(2, "Bo", moves = 2)
        check()
        assertFalse(isQuiet())
    }

    @Test
    fun asksLittle() {
        game(1, "Ada", moves = 2)
        game(2, "Bo")
        openList()
        val list = "GET /api/v1/players/7/games/?ended__isnull=true&page_size=50&page=1"
        val challenges = "GET /api/v1/me/challenges/?page_size=50"
        site.signIn(context)
        assertEquals(listOf("GET /api/v1/me/", list, "GET /api/v1/games/2/", challenges), check())
        assertEquals(listOf(list, "GET /api/v1/games/2/", challenges), check())
        shadowOf(manager).setNotificationsEnabled(false)
        assertEquals(emptyList<String>(), check())
    }

    @Test
    fun afterAnErrorItWaitsForTheNextTime() {
        game(1, "Ada", moves = 2)
        game(2, "Bo", moves = 2)
        game(3, "Cy", moves = 2)
        for (problem in listOf(site.error(429), OgsException(Problem.NO_CONNECTION))) {
            site.surprises["GET /api/v1/players"] = { throw problem }
            assertEquals(1, check().count { "players" in it })
            assertNull(shown)
        }
        site.surprises.clear()
        // What was read before the error is told.
        site.surprises["GET /api/v1/games/2/"] = { throw site.error(429) }
        assertEquals("GET /api/v1/games/2/", check().last())
        assertEquals("Your turn against Ada" to null, shown)
        site.surprises.clear()
        check()
        assertEquals("Your turn in 3 games" to "Ada, Bo, Cy", shown)
        assertNotNull(jobs.getPendingJob(TURN_JOB))
    }

    @Test
    fun oneStrangeGameDoesNotHideTheOthers() {
        game(1, "Ada", moves = 2)
        game(2, "Bo", moves = 2)
        site.surprises["GET /api/v1/games/1/"] = { throw site.error(404) }
        check()
        assertEquals("Your turn against Bo" to null, shown)
    }

    @Test
    fun asksToSignInAgainOnlyOnce() {
        game(1, "Ada", moves = 2)
        site.accessToken = "revoked"
        site.refreshToken = "revoked"
        check()
        assertEquals("You are no longer told when it is your turn" to "OGS no longer accepts this sign-in. Sign in again.", shown)
        assertNull(jobs.getPendingJob(TURN_JOB))
        assertFalse(Account(context).isSignedIn)

        // After signing in it goes on.
        site.signIn(context)
        watch.schedule(isSignedIn = true)
        check()
        assertEquals("Your turn against Ada" to null, shown)
    }

    @Test
    fun signingOutDuringACheckTellsNothing() {
        game(1, "Ada", moves = 2)
        site.surprises["GET /api/v1/games/1/"] = {
            Account(context).signOut()
            watch.turnOff()
        }
        check()
        assertNull(shown)
        site.signIn(context)
        assertFalse(watch.isOn)
    }

    @Test
    fun stopsWhenThePhoneSaysSo() {
        game(1, "Ada", moves = 2)
        site.requests.clear()
        watch.check { true }
        assertEquals(0, site.asked().count { "/games/1/" in it })
        assertNull(shown)
    }

    // The chat

    private val chatNotifications get() = manager.activeNotifications.filter { it.id == CHAT_NOTIFICATION }
    private fun chat(id: Long) = chatNotifications.singleOrNull { it.tag == "$id" }?.notification
    private fun Notification.words() = extras.getString(Notification.EXTRA_TITLE) to extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()

    /** Against Ada; with an even number of [moves] it is my turn. */
    private fun chatted(id: Long, moves: Int = 1): FakeGame {
        val places = Array(moves) { it to 5 }
        live.games[id] = gameData(id, "correspondence", at = System.currentTimeMillis(), *places)
        live.chats[id] = mutableListOf()
        return game(id, "Ada", moves)
    }

    /** [seconds] from now, because the lines from before the switch are not told. */
    private fun line(id: Long, text: Any, seconds: Long, by: Long = 8, channel: String = "main") {
        live.chats.getValue(id) += chatLine("$id-$text", text, by, System.currentTimeMillis() / 1000 + seconds, channel)
    }

    private fun connections() = live.names().count { it == "authenticate" }

    @Test
    fun tellsEachLineOnce() {
        installBaduk(context)
        watch.turnOff()
        chatted(1, moves = 2)
        chatted(2)
        line(1, "Old", -60)
        assertEquals(0, connections())
        watch.turnChat(true)
        assertNotNull(jobs.getPendingJob(TURN_JOB))
        // Of the turns nothing is asked.
        assertEquals(0, check().count { "/games/1/" in it || "challenges" in it })
        assertEquals(1, connections())
        assertFalse(live.isOpen)
        assertEquals(0, shadowOf(manager).size())

        line(1, "Hi\u202e there", 10)
        line(1, "Watching", 11, by = 9, channel = "spectator")
        line(1, "Plan", 12, channel = "malkovich")
        line(1, JSONObject("""{"type": "review", "review_id": 3}"""), 13)
        line(2, "Good luck", 10)
        check()
        assertEquals("Ada wrote to you" to "Hi there", chat(1)!!.words())
        assertEquals("Ada wrote to you" to "Good luck", chat(2)!!.words())
        // Another line replaces it; the same ones are quiet.
        line(1, "x".repeat(400), 20)
        check()
        assertEquals("Hi there\n" + "x".repeat(200) + "…", chat(1)!!.words().second)
        assertEquals(0, chat(1)!!.flags and Notification.FLAG_ONLY_ALERT_ONCE)
        assertTrue(chat(2)!!.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)

        // On the locked phone there is not what they wrote.
        val shown = chat(1)!!
        assertEquals(Notification.VISIBILITY_PRIVATE, shown.visibility)
        assertEquals("Ada wrote to you" to null, shown.publicVersion.words())
        assertEquals("chat", shown.channelId)
        for (id in 1L..2) shadowOf(chat(id)!!.contentIntent).savedIntent.run {
            assertEquals(id, getLongExtra("ogsGameId", -1))
            assertTrue(getBooleanExtra("ogsChat", false))
        }

        // Swiped away, it does not come back with the next line.
        manager.cancel("1", CHAT_NOTIFICATION)
        check()
        assertNull(chat(1))
        line(1, "Bye", 30)
        check()
        assertEquals("Bye", chat(1)!!.words().second)
        // Answered on the site.
        line(1, "Thanks", 40, by = 7)
        // The site took it away.
        live.chats.getValue(2).clear()
        check()
        assertEquals(0, chatNotifications.size)
        assertFalse(context.getSharedPreferences("turns", Context.MODE_PRIVATE).all.toString().contains("Bye"))
    }

    @Test
    fun saysTheTurnAndTheLineTogether() {
        watch.turnChat(true)
        val game = chatted(1, moves = 2)
        line(1, "Hi", 10)
        // The socket has told the game too.
        assertEquals(0, check().count { "/games/1/" in it })
        assertEquals("Your turn, and Ada wrote to you" to "Hi", chat(1)!!.words())
        assertEquals(1, shadowOf(manager).size())
        check()
        assertEquals("Your turn, and Ada wrote to you" to "Hi", chat(1)!!.words())
        assertNull(shown)
        // Played on the site.
        game.moves += Point(3, 3)
        live.games[1] = gameData(1, "correspondence", at = System.currentTimeMillis(), 0 to 5, 1 to 5, 3 to 3)
        check()
        assertEquals("Ada wrote to you" to "Hi", chat(1)!!.words())
        assertNull(shown)
    }

    @Test
    fun theChatOfAWatchedGameIsOfBaduk() {
        watch.turnChat(true)
        chatted(1)
        line(1, "Hi", 10)
        watchedGames = setOf(1)
        check()
        assertEquals(0, connections())
        watchedGames = emptySet()
        watch.seenChat(1, listOf(parseChatLine(live.chats.getValue(1).single())!!))
        check()
        assertNull(chat(1))
        line(1, "Hello?", 20)
        check()
        assertEquals("Hello?", chat(1)!!.words().second)
        watch.seenChat(1, emptyList())
        assertNull(chat(1))
        check()
        assertNull(chat(1))
        // A game that began later has no old lines.
        chatted(3)
        line(3, "Good game", 5)
        check()
        assertEquals("Good game", chat(3)!!.words().second)
    }

    @Test
    fun withoutTheSocketTheTurnsAreStillTold() {
        watch.turnChat(true)
        chatted(1, moves = 2)
        line(1, "Hi", 10)
        live.isReachable = false
        check()
        assertEquals("Your turn against Ada" to null, shown)
        assertEquals(1, live.urls.size)
        assertEquals(0, chatNotifications.size)
        // Offline not even the socket is tried.
        site.surprises["GET /api/v1/players"] = { throw OgsException(Problem.NO_CONNECTION) }
        check()
        assertEquals(1, live.urls.size)
        // The next time it is told.
        site.surprises.clear()
        live.isReachable = true
        check()
        assertEquals("Ada wrote to you" to "Hi", chat(1)!!.words())
    }

    @Test
    fun forgetsTheChats() {
        watch.turnChat(true)
        chatted(1)
        line(1, "Hi", 10)
        check()
        assertEquals(1, chatNotifications.size)
        watch.turnOff()
        assertTrue(watch.isChatOn && jobs.getPendingJob(TURN_JOB) != null)
        watch.forget()
        assertEquals(0, shadowOf(manager).size())
        assertNull(jobs.getPendingJob(TURN_JOB))
        assertTrue(context.getSharedPreferences("turns", Context.MODE_PRIVATE).all.isEmpty())

        // Only this kind is blocked.
        watch.turnChat(true)
        manager.getNotificationChannel("chat").importance = NotificationManager.IMPORTANCE_NONE
        assertTrue(watch.isChatBlocked && !watch.isBlocked)
        assertEquals(emptyList<String>(), check())
    }
}
