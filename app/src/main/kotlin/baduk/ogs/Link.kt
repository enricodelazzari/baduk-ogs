package baduk.ogs

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences.OnSharedPreferenceChangeListener
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Binder
import android.os.IBinder
import android.os.RemoteException
import android.os.SystemClock
import baduk.ogs.link.OgsLink
import baduk.ogs.link.OgsListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONException
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

const val LINK_VERSION = 1

private const val OVERVIEW_MILLIS = 20_000L
private const val RANK_MILLIS = 60 * 60 * 1000L

/** The list of the open challenges is followed until nobody asks for it for this long. */
private const val CHALLENGES_MILLIS = 60_000L

/** At most how often to tell that the open challenges have changed. */
private const val CHALLENGES_PAUSE_MILLIS = 3_000L

/** After something that begins a game the connection waits for who will play it. */
private const val HOLD_MILLIS = 30_000L
private const val READY_MILLIS = 15_000L

/** What Baduk uses to play on OGS; the commands and the events are in LINK.md. */
class LinkService : Service() {

    private lateinit var link: Link

    @Volatile
    private var listener: OgsListener? = null
    private val death = IBinder.DeathRecipient { listen(null) }

    private val binder = object : OgsLink.Stub() {
        override fun version(): Int {
            checkCaller()
            return LINK_VERSION
        }

        override fun call(command: String, json: String): String {
            checkCaller()
            return link.call(command, json).toString()
        }

        override fun listen(listener: OgsListener?) {
            checkCaller()
            this@LinkService.listen(listener)
        }
    }

    /** Android already asks for our permission, which only an app with our signature can have; this does not depend on it. */
    private fun checkCaller() {
        val callers = packageManager.getPackagesForUid(Binder.getCallingUid()).orEmpty()
        if (callers.none { packageManager.checkSignatures(packageName, it) == PackageManager.SIGNATURE_MATCH }) {
            throw SecurityException("Another signature")
        }
    }

    @Synchronized
    private fun listen(new: OgsListener?) {
        listener?.asBinder()?.unlinkToDeath(death, 0)
        listener = new
        try {
            new?.asBinder()?.linkToDeath(death, 0)
        } catch (_: RemoteException) {
            listener = null
        }
        // Without who listens nobody plays.
        if (listener == null) link.stop()
    }

    override fun onCreate() {
        super.onCreate()
        link = Link(this) { event, json ->
            try {
                listener?.onEvent(event, json.toString())
            } catch (_: RemoteException) {
                // It is dead: Android tells it.
            }
        }
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onUnbind(intent: Intent): Boolean {
        listen(null)
        return false
    }

    override fun onDestroy() {
        link.close()
        super.onDestroy()
    }
}

/**
 * Does what Baduk asks. A [call] waits on the thread of who calls, also for the REST requests, which go one at a time. What
 * goes through the socket is all on another thread, so that a move never waits for them; [tell] is always called there.
 */
class Link(private val context: Context, private val tell: (event: String, JSONObject) -> Unit) {

    private val account = Account(context)
    private val watch = TurnWatch(context)
    private val thread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + thread)

    /** The challenges that Baduk knows, by key. */
    private val challenges = ConcurrentHashMap<String, Challenge>()

    // Only on the thread of the socket
    private val connection = LiveConnection(scope, account::liveIdentity)
    private val games = mutableMapOf<Long, LiveGame>()
    private val automatch = Automatch(connection, scope, ::onMatch)
    private val graph = SeekGraph(connection, ::onChallenges)
    private var hold: Job? = null
    private var following: Job? = null
    private var tellingChallenges: Job? = null

    private class Overview(
        val userId: Long, val at: Long, val games: List<OpenGame>, val received: List<Challenge>, val waiting: List<Challenge>,
    )

    @Volatile
    private var overview: Overview? = null

    /** Something is no longer as in [overview]. */
    @Volatile
    private var isChanged = false
    private val reading = Any()

    @Volatile
    private var rank: Pair<Long, Int?>? = null

    /** The user can also sign out in this app, or OGS can end it. */
    private val settings = context.getSharedPreferences("account", Context.MODE_PRIVATE)
    private val onAccount = OnSharedPreferenceChangeListener { settings, name ->
        if (name == "session" && !settings.contains("session")) scope.launch {
            forgetUser()
            tell("signedOut", JSONObject())
        }
    }

    private val networks = context.getSystemService(ConnectivityManager::class.java)
    private val onNetwork = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = connection.hurry()
    }

    init {
        connection.add(object : LiveConnection.Listener {
            override fun onState(state: LiveConnection.State) {
                if (state != LiveConnection.State.CLOSED) tell("connection", connectionJson(state, connection.problem))
            }

            override fun onEvent(name: String, data: Any?) {
                if (name == "active_game") onActiveGame(data as? JSONObject ?: return)
            }
        })
        settings.registerOnSharedPreferenceChangeListener(onAccount)
        networks.registerDefaultNetworkCallback(onNetwork)
    }

    fun close() {
        settings.unregisterOnSharedPreferenceChangeListener(onAccount)
        networks.unregisterNetworkCallback(onNetwork)
        live { stopNow() }
        scope.cancel()
        thread.close()
    }

    /** Nobody listens any more. */
    fun stop() {
        scope.launch { stopNow() }
    }

    private fun stopNow() {
        games.values.forEach(LiveGame::stop)
        games.clear()
        watchedGames = emptySet()
        automatch.abandon()
        graph.stop()
        for (job in listOf(hold, following, tellingChallenges)) job?.cancel()
        hold = null
        connection.close()
    }

    private fun forgetUser() {
        stopNow()
        connection.forget()
        challenges.clear()
        overview = null
        rank = null
    }

    private fun <T> live(block: suspend () -> T): T = runBlocking(thread) { block() }

    /** Closes the connection when nothing needs it. Later, because this can be called by the connection itself. */
    private fun release() {
        scope.launch {
            if (games.isEmpty() && !automatch.isOn && !graph.isOn && hold == null) connection.close()
        }
    }

    private fun holdConnection() {
        hold?.cancel()
        hold = scope.launch {
            delay(HOLD_MILLIS)
            hold = null
            release()
        }
    }

    // Commands

    fun call(command: String, text: String): JSONObject = try {
        run(command, JSONObject(text))
    } catch (e: OgsException) {
        failureJson(e)
    } catch (e: JSONException) {
        failureJson(OgsException(Problem.BAD_ANSWER, "$command: ${e.message}"))
    }

    private fun run(command: String, json: JSONObject): JSONObject {
        when (command) {
            "account" -> return accountJson(account.isSignedIn, if (account.isSignedIn) user() else null)
            "signOut" -> signOut()
            "overview" -> return overview()
            "openChallenges" -> return openChallenges()
            "newChallenge" -> challenge(json)
            "accept" -> return accept(known(json))
            "remove" -> remove(known(json))
            "findMatch" -> findMatch(json.getInt("size"), json.getString("speed"))
            "cancelMatch" -> cancelMatch()
            "watchGame" -> watchGame(json.getLong("id"))
            "unwatchGame" -> unwatchGame(json.getLong("id"))
            "act" -> act(json.getLong("id"), actOf(json))
            "sgf" -> return sgf(json.getLong("id"))
            "notifications" -> return notifications(wish(json, "on"), wish(json, "chat"))
            else -> throw OgsException(Problem.BAD_ANSWER, "Unknown command: $command")
        }
        return JSONObject()
    }

    private fun rank(player: Player): Int? {
        val now = SystemClock.elapsedRealtime()
        rank?.let { (at, rank) -> if (now - at < RANK_MILLIS) return rank }
        return try {
            account.rank(player).also { rank = now to it }
        } catch (e: OgsException) {
            if (e.problem == Problem.SIGNED_OUT) throw e
            null
        }
    }

    private fun user(): Player = account.me().let { it.copy(rank = rank(it)) }

    private fun signOut() {
        val revoke = account.signOut()
        watch.forget()
        scope.launch(Dispatchers.IO) {
            try {
                revoke()
            } catch (_: OgsException) {
                // The tokens are forgotten here in any case.
            }
        }
    }

    /** Null when nothing has to change. */
    private fun wish(json: JSONObject, name: String) = if (json.isNull(name)) null else json.getBoolean(name)

    private fun notifications(isWanted: Boolean?, isChatWanted: Boolean?): JSONObject {
        if ((isWanted == true || isChatWanted == true) && !account.isSignedIn) throw OgsException(Problem.SIGNED_OUT)
        if (isChatWanted != null) watch.turnChat(isChatWanted && !watch.isChatBlocked)
        if (isWanted == true && !watch.isBlocked) {
            watch.turnOn()
            overview?.let(::tellSeen)
        } else if (isWanted == false) {
            watch.turnOff()
        }
        return notificationsJson(watch)
    }

    private fun tellSeen(overview: Overview) {
        watch.seen(overview.games.filter { !it.isLive }, account.me(), isAll = true)
        watch.seenChallenges(overview.received)
    }

    private fun overview(): JSONObject = synchronized(reading) {
        val user = user()
        val now = SystemClock.elapsedRealtime()
        val overview = overview?.takeIf { it.userId == user.id && !isChanged && now - it.at < OVERVIEW_MILLIS } ?: run {
            // What happens from here on is not in what is read now.
            isChanged = false
            val (received, waiting) = readChallenges(user)
            Overview(user.id, now, readGames(user), received, waiting).also { this.overview = it }
        }
        tellSeen(overview)
        overviewJson(overview.games, overview.received, overview.waiting, user, user.rank)
    }

    /** First those where the user has to move, and first of all the one with the least time. */
    private fun readGames(user: Player): List<OpenGame> {
        val now = System.currentTimeMillis()
        return account.gamesInProgress(user, withLive = true).mapNotNull { id ->
            try {
                account.game(id).game
            } catch (e: OgsException) {
                // One game that cannot be read does not hide the others.
                if (e.problem != Problem.BAD_ANSWER || e.code >= 500) throw e
                null
            }
        }.filter { it.phase != FINISHED && it.isBlack(user.id) != null }.sortedWith(
            compareBy({ !it.isTurnOf(user.id) }, { it.timeLeft(it.isBlackToPlay, now) ?: Long.MAX_VALUE }, { it.id }),
        )
    }

    /** Those that wait for the user, and those of the user. */
    private fun readChallenges(user: Player): Pair<List<Challenge>, List<Challenge>> {
        val (sent, others) = account.directChallenges().partition { it.isFrom(user) }
        val received = others.filter { it.isFor(user) }
        val waiting = account.ownOpenChallenges(user) + sent
        for (challenge in received + waiting) challenges[challenge.key] = challenge
        return received to waiting
    }

    private fun readOpen(): OpenChallenges {
        val followed = live {
            graph.start()
            connection.open()
            following?.cancel()
            following = scope.launch {
                delay(CHALLENGES_MILLIS)
                graph.stop()
                release()
            }
            graph.list()
        }
        return (followed ?: account.openChallenges()).also { all -> for (challenge in all.challenges) challenges[challenge.key] = challenge }
    }

    private fun openChallenges(): JSONObject {
        val user = user()
        val open = readOpen()
        return openChallengesJson(
            open.challenges.filter { it.isOpenTo(user, user.rank) }.sortedByDescending { it.id }, open.strange, user, user.rank,
        )
    }

    private fun known(json: JSONObject): Challenge =
        challenges[json.getString("key")] ?: throw OgsException(Problem.CHALLENGE_TAKEN, "Unknown: ${json.getString("key")}")

    /** Sends the challenge once; if the answer is lost, the lists tell what happened. */
    private fun challenge(json: JSONObject) {
        val user = account.me()
        val usual = NewGame()
        val game = NewGame(
            size = json.optInt("size", usual.size).coerceIn(BoardSizes),
            days = json.optInt("days", usual.days).coerceIn(1, 28),
            isRanked = json.optBoolean("ranked", usual.isRanked),
            color = json.text("color").ifEmpty { usual.color },
            rules = json.text("rules").ifEmpty { usual.rules },
        )
        val opponent = json.text("opponent").ifEmpty { null }?.let(account::findPlayer)
        if (opponent?.id == user.id) throw OgsException(Problem.YOURSELF)
        val before = overview
        isChanged = true
        attempt({ account.challenge(game, opponent) }) { failure ->
            if (failure.code in 400..499) return@attempt false
            // The new challenge cannot be told from the others.
            if (before == null) throw failure
            val old = before.waiting.map { it.key }
            val isWaiting = readChallenges(user).second.any {
                it.key !in old && it.isDirect == (opponent != null) && (opponent == null || it.challenged?.id == opponent.id)
            }
            // Somebody may have accepted it at once.
            isWaiting || account.gamesInProgress(user, withLive = true).any { id -> before.games.none { it.id == id } }
        }
    }

    /** Begins the game. */
    private fun accept(challenge: Challenge): JSONObject {
        val user = account.me()
        if (challenge.terms?.isLive == true) awaitReady()
        var gameId = challenge.gameId
        isChanged = true
        attempt({ gameId = account.accept(challenge) }) {
            val isBegun = gameId > 0 && gameId in account.gamesInProgress(user, withLive = true)
            if (!isBegun) {
                val left = if (challenge.isDirect) readChallenges(user).first else readOpen().challenges
                if (left.none { it.key == challenge.key }) throw OgsException(Problem.CHALLENGE_TAKEN)
            }
            isBegun
        }
        challenges -= challenge.key
        return acceptedJson(gameId)
    }

    /** A live game begins at once: the user must be able to play it. */
    private fun awaitReady() = live {
        connection.retry()
        holdConnection()
        when (connection.await(READY_MILLIS)) {
            LiveConnection.State.READY -> {}
            LiveConnection.State.GUEST -> throw connection.problem ?: OgsException(Problem.LIVE_UNAVAILABLE)
            else -> throw OgsException(Problem.NO_CONNECTION, connection.problem?.details)
        }
    }

    /** Withdraws a challenge of the user, or declines one of somebody else. */
    private fun remove(challenge: Challenge) {
        val user = account.me()
        isChanged = true
        attempt({ account.remove(challenge) }) {
            readChallenges(user).let { (received, waiting) -> received + waiting }.none { it.key == challenge.key }
        }
        challenges -= challenge.key
    }

    /**
     * Sends something once. When the site refuses it, or its answer is lost, [isDone] reads the lists to see whether
     * it happened anyway, or throws a better explanation.
     */
    private fun attempt(send: () -> Unit, isDone: (OgsException) -> Boolean) {
        val failure = try {
            return send()
        } catch (e: OgsException) {
            if (e.problem in NotSent) throw e
            e
        }
        val isRefused = failure.code in 400..499
        try {
            if (isDone(failure)) return
        } catch (e: OgsException) {
            if (e.problem == Problem.SIGNED_OUT) throw e
            if (e.problem == Problem.CHALLENGE_TAKEN) throw OgsException(e.problem, failure.details, failure.code)
            if (!isRefused) throw OgsException(Problem.NO_ANSWER, failure.details)
        }
        throw OgsException(if (failure.code >= 400) Problem.CHALLENGE_REFUSED else Problem.CHALLENGE_NOT_RECEIVED, failure.details, failure.code)
    }

    private fun sgf(id: Long): JSONObject {
        val game = account.game(id).game
        val result = game.result ?: throw OgsException(Problem.NOT_FINISHED)
        return sgfJson(account.sgf(id), result.endedAt)
    }

    // Live games

    private fun findMatch(size: Int, speed: String) {
        if (speed !in Speeds) throw OgsException(Problem.BAD_ANSWER, "Unknown speed: $speed")
        account.me()
        live {
            connection.retry()
            automatch.find(size, speed)
        }
    }

    /** Ends when it is clear that no game begins, or that one did. */
    private fun cancelMatch() = live {
        automatch.cancel()
        automatch.awaitEnd()
    }

    private fun onMatch(state: String, gameId: Long, error: OgsException?) {
        if (state == "found") {
            isChanged = true
            holdConnection()
        }
        tell("match", matchJson(state, gameId, error))
        release()
    }

    private fun watchGame(id: Long) {
        val user = account.me()
        live {
            connection.retry()
            val old = games[id]
            if (old != null) return@live old.tell()
            games[id] = LiveGame(id, user, account, connection, scope, Dispatchers.IO, { game, news -> onChat(game, news, user) }) { onGame(it, user) }
                .also(LiveGame::start)
            watchedGames = games.keys.toSet()
        }
    }

    private fun unwatchGame(id: Long) = live {
        games.remove(id)?.stop()
        watchedGames = games.keys.toSet()
        release()
    }

    private fun act(id: Long, act: Act) = live {
        val game = games[id] ?: throw OgsException(Problem.MOVE_REFUSED, "Game $id is not watched")
        game.act(act)
    }

    private fun onGame(live: LiveGame, user: Player) {
        val game = live.game ?: return
        val known = overview?.games?.find { it.id == game.id }
        if (known == null || known.moves.size != game.moves.size || known.phase != game.phase) isChanged = true
        tell("game", gameJson(game, user, connection.drift, game.isLive && !live.isCurrent && game.result == null, live.canCancel, live.canUndo, live.canChat))
        if (!game.isLive && live.isPlayer) watch.seen(listOf(game), user, isAll = false)
    }

    private fun onChat(live: LiveGame, news: ChatNews, user: Player) {
        val game = live.game ?: return
        tell("chat", chatJson(game, news, user))
        if (!game.isLive && live.isPlayer) watch.seenChat(game.id, news.lines)
    }

    /** The site tells these at every connection, and when they change. */
    private fun onActiveGame(json: JSONObject) {
        val known = overview?.games ?: return
        val game = known.find { it.id == json.optLong("id") }
        val isOver = json.text("phase") == FINISHED
        val isSame = if (game == null) isOver else !isOver && game.moves.size == json.optInt("move_number") && game.phase == json.text("phase")
        if (isSame || isChanged || json.optLong("id") in games) return
        isChanged = true
        tell("overviewChanged", JSONObject())
    }

    private fun onChallenges() {
        if (tellingChallenges?.isActive == true) return
        tellingChallenges = scope.launch {
            delay(CHALLENGES_PAUSE_MILLIS)
            if (graph.isOn) tell("challengesChanged", JSONObject())
        }
    }
}
