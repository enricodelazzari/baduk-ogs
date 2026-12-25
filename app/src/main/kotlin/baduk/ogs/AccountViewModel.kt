package baduk.ogs

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What is on screen when no game is open. */
enum class Page { GAMES, NEW_GAME, OPEN_CHALLENGES }

/** With these the site did nothing, and there is nothing to read. */
private val NotSent = listOf(Problem.SIGNED_OUT, Problem.NO_CONNECTION, Problem.TOO_MANY_REQUESTS)

/** The correspondence games in progress of the user, the open one, and the challenges from which they begin. */
class AccountViewModel(application: Application, private val savedState: SavedStateHandle) : AndroidViewModel(application) {

    private val account = Account(application)
    private val watch = TurnWatch(application)
    private val settings = application.getSharedPreferences("newGame", Context.MODE_PRIVATE)

    var isSignedIn by mutableStateOf(account.isSignedIn)
        private set

    /** Null until the site says who the user is. */
    var player by mutableStateOf<Player?>(null)
        private set

    /** Null until the list is complete once. */
    var games by mutableStateOf<List<OpenGame>?>(null)
        private set

    /** The number of the open game, or null when the list is on screen. */
    var openId by mutableStateOf(savedState.get<Long>("open"))
        private set

    var page by mutableStateOf(Page.valueOf(savedState.get<String>("page") ?: Page.GAMES.name))
        private set

    /** The challenges that wait for the user. */
    var received by mutableStateOf(emptyList<Challenge>())
        private set

    /** Those of the user that nobody has accepted yet; null until they are read. */
    var waiting by mutableStateOf<List<Challenge>?>(null)
        private set

    /** Those of the others that the user can accept; null until they are read. */
    var openChallenges by mutableStateOf<List<Challenge>?>(null)
        private set

    /** The challenge that the user is looking at. */
    var challenge by mutableStateOf<Challenge?>(null)
        private set

    /** The choices of the last time, or the usual ones. */
    var newGame by mutableStateOf(lastNewGame())
        private set
    var opponentName by mutableStateOf(savedState["opponent"] ?: "")
        private set

    /** The open game with its board, or null until it arrives. */
    var game by mutableStateOf<OpenGame?>(null)
        private set

    /** Which of the positions of [game] is on screen. */
    var shown by mutableStateOf(0)
        private set

    /** Where the user is about to play. */
    var chosen by mutableStateOf<Point?>(null)
        private set

    /** The game where a move is being sent. */
    private var sendingTo by mutableStateOf<Long?>(null)

    /** Whether something about a challenge is being sent. */
    private var isActing by mutableStateOf(false)
    val isSending get() = sendingTo != null || isActing

    /** After a move the game must be read again before another one. */
    private var isOld by mutableStateOf(false)

    var isLoading by mutableStateOf(false)
        private set
    private var loading: Job? = null
    var error by mutableStateOf<Failure?>(null)
        private set

    /** When the games were read: the time left is that of then. */
    var now by mutableLongStateOf(System.currentTimeMillis())
        private set

    val canPlay get() = !isSending && !isOld && player?.let { game?.isTurnOf(it.id) } == true

    /** Whether the user wants to be told when it is their turn. */
    var isWatching by mutableStateOf(watch.isOn)
        private set

    /** Whether the settings of the phone do not let the app tell them. */
    var isWatchBlocked by mutableStateOf(false)
        private set

    private var isOnScreen = false

    /** Each time the app comes back on screen; a rotation does not count. */
    fun resume() {
        val isBack = !isOnScreen
        isOnScreen = true
        if (account.hasAnswer) load { finishSignIn() } else if (isSignedIn && isBack) reload()
        updateWatch()
        // Or, if the user refused it just now, still until it is allowed.
        isWatchBlocked = watch.isBlocked && (isWatching || isWatchBlocked)
    }

    fun leave() {
        isOnScreen = false
        updateWatch()
    }

    private fun updateWatch() {
        isListOpen = isOnScreen && isSignedIn && openId == null && page == Page.GAMES
        watch.schedule(isSignedIn)
    }

    /** After asking the permission, if Android needs it. */
    fun watchTurns(isWanted: Boolean) {
        isWatchBlocked = isWanted && watch.isBlocked
        isWatching = isWanted && !isWatchBlocked
        if (isWatching) {
            watch.turnOn()
            tellSeen(games ?: return, isAll = true)
            if (waiting != null && isOnScreen) watch.seenChallenges(received)
        } else {
            watch.turnOff()
        }
    }

    private fun tellSeen(games: List<OpenGame>, isAll: Boolean) {
        if (isOnScreen) player?.let { watch.seen(games, it, isAll) }
    }

    /** Opens the game with this number, or the list if it is 0. */
    fun openFromNotification(id: Long) {
        if (!isSignedIn) return
        show(id.takeIf { it > 0 })
        // To read it again.
        isOnScreen = false
    }

    private suspend fun finishSignIn() {
        withContext(Dispatchers.IO) { account.finishSignIn() }
        isSignedIn = account.isSignedIn
        updateWatch()
        if (isSignedIn) loadGames()
    }

    fun startSignIn(): Uri? = try {
        error = null
        account.startSignIn()
    } catch (e: OgsException) {
        error = Failure(e)
        null
    }

    fun failToOpenBrowser() {
        error = Failure(R.string.no_browser, null)
    }

    fun signOut() {
        val revoke = account.signOut()
        watchTurns(false)
        forget()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                revoke()
            } catch (_: OgsException) {
                // The tokens are forgotten here in any case.
            }
        }
    }

    private fun forget() {
        loading?.cancel()
        isLoading = false
        isSignedIn = false
        player = null
        games = null
        received = emptyList()
        waiting = null
        openChallenges = null
        writeOpponent("")
        error = null
        show(null)
    }

    fun reload() {
        val id = openId
        // The game is read in any case after a move.
        if (id != null && id == sendingTo) return
        when {
            id != null -> load { loadGame(id) }
            page == Page.GAMES -> load { loadGames() }
            page == Page.OPEN_CHALLENGES -> load { loadOpenChallenges() }
        }
    }

    /** One thing at a time: the latest. */
    private fun load(block: suspend () -> Unit) {
        loading?.cancel()
        isLoading = true
        error = null
        loading = viewModelScope.launch {
            try {
                block()
            } catch (e: OgsException) {
                if (isActive) fail(e)
            }
            if (isActive) isLoading = false
        }
    }

    private fun fail(e: OgsException) {
        if (e.problem == Problem.SIGNED_OUT) forget()
        error = Failure(e)
    }

    private suspend fun me(): Player = player ?: withContext(Dispatchers.IO) { account.me() }.also { player = it }

    private suspend fun loadGames() {
        val me = me()
        val ids = withContext(Dispatchers.IO) { account.gamesInProgress(me) }
        val found = mutableListOf<OpenGame>()
        var strange: OgsException? = null
        try {
            loadChallenges(me)
        } catch (e: OgsException) {
            // The games can be played in any case.
            if (e.problem != Problem.BAD_ANSWER) throw e
            strange = e
        }
        for (id in ids) {
            try {
                found += withContext(Dispatchers.IO) { account.game(id, me, withBoard = false) }
            } catch (e: OgsException) {
                // One game that cannot be read does not hide the others.
                if (e.problem != Problem.BAD_ANSWER || e.code >= 500) throw e
                strange = e
            }
        }
        now = System.currentTimeMillis()
        games = sorted(found, me)
        tellSeen(found, isAll = true)
        strange?.let { throw it }
    }

    private suspend fun loadChallenges(me: Player) {
        val (sent, others) = withContext(Dispatchers.IO) { account.directChallenges() }.partition { it.isFrom(me) }
        received = others.filter { it.isFor(me) }
        if (isOnScreen) watch.seenChallenges(received)
        waiting = withContext(Dispatchers.IO) { account.ownOpenChallenges(me) } + sent
    }

    private suspend fun loadOpenChallenges() {
        val me = me()
        openChallenges = withContext(Dispatchers.IO) { account.openChallenges(me, account.rank(me)) }
    }

    /** First those where the user has to move, and first of all the one with the least time. */
    private fun sorted(games: List<OpenGame>, me: Player) = games.filter { it.phase != "finished" }.sortedWith(
        compareBy({ !it.isTurnOf(me.id) }, { it.timeLeft(it.isBlackToPlay, now) ?: Long.MAX_VALUE }, { it.id }),
    )

    private suspend fun loadGame(id: Long): OpenGame {
        val me = me()
        val read = withContext(Dispatchers.IO) { account.game(id, me, withBoard = true) }
        now = System.currentTimeMillis()
        games = games?.let { games -> sorted(games.filter { it.id != id } + read, me) }
        tellSeen(listOf(read), isAll = false)
        if (openId != id) return read
        // The user may be looking at the earlier moves, or have chosen a point, when the app comes back on screen.
        if (read.moves != game?.moves) {
            shown = read.positions.lastIndex
            chosen = null
        }
        game = read
        isOld = false
        return read
    }

    fun open(id: Long) {
        show(id)
        reload()
    }

    fun openPage(page: Page) {
        show(null, page)
        openChallenges = null
        error = null
        if (page == Page.OPEN_CHALLENGES) reload()
    }

    /** Back to the list. */
    fun close() {
        show(null)
        if (games == null) reload() else {
            loading?.cancel()
            isLoading = false
            error = null
        }
    }

    private fun show(id: Long?, page: Page = Page.GAMES) {
        openId = id
        savedState["open"] = id
        this.page = page
        savedState["page"] = page.name
        challenge = null
        game = null
        chosen = null
        isOld = false
        updateWatch()
    }

    fun showPosition(index: Int) {
        shown = index.coerceIn(game?.positions?.indices ?: return)
        chosen = null
    }

    /** Nothing is sent yet. */
    fun choose(point: Point) {
        val position = game?.positions?.getOrNull(shown) ?: return
        if (canPlay && shown == game?.positions?.lastIndex && position.board[point] == null) chosen = point
    }

    fun playChosen() {
        chosen?.let(::play)
    }

    fun pass() = play(null)

    /** Sends the move once, then reads the game to see what happened. */
    private fun play(point: Point?) {
        val before = game ?: return
        if (!canPlay) return
        val id = before.id
        loading?.cancel()
        isLoading = false
        sendingTo = id
        error = null
        viewModelScope.launch {
            var failure: OgsException? = null
            try {
                withContext(Dispatchers.IO) { account.play(id, point) }
            } catch (e: OgsException) {
                failure = e
            }
            if (failure?.problem !in NotSent) {
                if (failure != null && failure.code in 400..499) failure = OgsException(Problem.REFUSED, failure.details, failure.code)
                if (openId == id) isOld = true
                try {
                    val moves = loadGame(id).moves
                    if (failure != null && failure.problem != Problem.REFUSED) {
                        val isPlayed = moves.size > before.moves.size && moves[before.moves.size] == point
                        failure = if (isPlayed) null else OgsException(Problem.NOT_RECEIVED, failure.details)
                    }
                } catch (e: OgsException) {
                    // It stays old: the user has to reload before playing again.
                    if (failure == null || e.problem == Problem.SIGNED_OUT) failure = e
                }
            }
            sendingTo = null
            failure?.let { fail(it) }
        }
    }

    // Challenges

    private fun lastNewGame(): NewGame {
        val usual = NewGame()
        fun <T> last(name: String, options: List<T>, usual: T) = options.find { "$it" == settings.getString(name, null) } ?: usual
        return NewGame(
            isOpen = last("isOpen", listOf(true, false), usual.isOpen),
            size = last("size", NewGame.Sizes, usual.size),
            days = last("days", NewGame.Days, usual.days),
            isRanked = last("isRanked", listOf(true, false), usual.isRanked),
            color = last("color", NewGame.Colors, usual.color),
            rules = last("rules", NewGame.Rules, usual.rules),
        )
    }

    fun choose(game: NewGame) {
        newGame = game
        settings.edit {
            putString("isOpen", "${game.isOpen}")
            putString("size", "${game.size}")
            putString("days", "${game.days}")
            putString("isRanked", "${game.isRanked}")
            putString("color", game.color)
            putString("rules", game.rules)
        }
    }

    fun writeOpponent(name: String) {
        opponentName = name
        savedState["opponent"] = name
    }

    fun look(challenge: Challenge?) {
        this.challenge = challenge
    }

    val canSendChallenge get() = !isSending && (newGame.isOpen || opponentName.isNotBlank())

    /** Sends the challenge once; if the answer is lost, the lists tell what happened. */
    fun sendChallenge() {
        if (!canSendChallenge) return
        val game = newGame
        val name = opponentName.trim()
        act {
            val me = me()
            val opponent = if (game.isOpen) null else withContext(Dispatchers.IO) { account.findPlayer(name) }
            if (opponent?.id == me.id) throw OgsException(Problem.YOURSELF)
            val oldChallenges = waiting?.map { it.key }
            val oldGames = games?.map { it.id }
            attempt({ account.challenge(game, opponent) }) { failure ->
                if (failure.code in 400..499) return@attempt false
                // The new challenge cannot be told from the others.
                if (oldChallenges == null) throw failure
                loadChallenges(me)
                val isWaiting = waiting.orEmpty().any {
                    it.key !in oldChallenges && it.isDirect == (opponent != null) && (opponent == null || it.challenged?.id == opponent.id)
                }
                // Somebody may have accepted it at once.
                isWaiting || oldGames != null && withContext(Dispatchers.IO) { account.gamesInProgress(me) }.any { it !in oldGames }
            }
            if (openId == null) show(null)
            reload()
        }
    }

    /** Begins the game and opens it. */
    fun accept(challenge: Challenge) = act {
        val me = me()
        var gameId = challenge.gameId
        attempt({ gameId = account.accept(challenge) }) {
            val isBegun = gameId > 0 && gameId in withContext(Dispatchers.IO) { account.gamesInProgress(me) }
            if (!isBegun) {
                if (challenge.isDirect) loadChallenges(me) else loadOpenChallenges()
                val left = if (challenge.isDirect) received else openChallenges.orEmpty()
                if (left.none { it.key == challenge.key }) throw OgsException(Problem.CHALLENGE_TAKEN)
            }
            isBegun
        }
        received = received.filter { it.key != challenge.key }
        if (openId == null) show(gameId.takeIf { it > 0 })
        reload()
    }

    /** Withdraws a challenge of the user, or declines one of somebody else. */
    fun remove(challenge: Challenge) = act {
        val me = me()
        attempt({ account.remove(challenge) }) {
            loadChallenges(me)
            (received + waiting.orEmpty()).none { it.key == challenge.key }
        }
        received = received.filter { it.key != challenge.key }
        waiting = waiting?.filter { it.key != challenge.key }
        reload()
    }

    /**
     * Sends something once. When the site refuses it, or its answer is lost, [isDone] reads the lists to see whether
     * it happened anyway, or throws a better explanation.
     */
    private suspend fun attempt(send: () -> Unit, isDone: suspend (OgsException) -> Boolean) {
        val failure = try {
            return withContext(Dispatchers.IO) { send() }
        } catch (e: OgsException) {
            if (e.problem in NotSent) throw e
            e
        }
        // Something read before would be shown after what is read now.
        loading?.cancel()
        isLoading = false
        try {
            if (isDone(failure)) return
        } catch (e: OgsException) {
            if (e.problem == Problem.SIGNED_OUT) throw e
            if (e.problem == Problem.CHALLENGE_TAKEN) throw OgsException(e.problem, failure.details, failure.code)
            if (failure.code !in 400..499) {
                // The list, unlike the choices of a new game, can be read again.
                if (openId == null && page == Page.NEW_GAME) show(null)
                throw OgsException(Problem.NO_ANSWER, failure.details)
            }
        }
        throw OgsException(if (failure.code >= 400) Problem.CHALLENGE_REFUSED else Problem.CHALLENGE_NOT_RECEIVED, failure.details, failure.code)
    }

    /** One thing at a time. */
    private fun act(block: suspend () -> Unit) {
        if (isSending) return
        isActing = true
        challenge = null
        error = null
        viewModelScope.launch {
            var failure: OgsException? = null
            try {
                block()
            } catch (e: OgsException) {
                failure = e
            }
            isActing = false
            // Not after signing out.
            if (isSignedIn) failure?.let(::fail)
        }
    }
}
