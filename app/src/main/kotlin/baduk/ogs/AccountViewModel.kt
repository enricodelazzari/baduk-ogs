package baduk.ogs

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The correspondence games in progress of the user, and the open one. */
class AccountViewModel(application: Application, private val savedState: SavedStateHandle) : AndroidViewModel(application) {

    private val account = Account(application)
    private val watch = TurnWatch(application)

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
    val isSending get() = sendingTo != null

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
        isListOpen = isOnScreen && isSignedIn && openId == null
        watch.schedule(isSignedIn)
    }

    /** After asking the permission, if Android needs it. */
    fun watchTurns(isWanted: Boolean) {
        isWatchBlocked = isWanted && watch.isBlocked
        isWatching = isWanted && !isWatchBlocked
        if (isWatching) {
            watch.turnOn()
            tellSeen(games ?: return, isAll = true)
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
        error = null
        show(null)
    }

    fun reload() {
        val id = openId
        // The game is read in any case after a move.
        if (id != null && id == sendingTo) return
        load { if (id == null) loadGames() else loadGame(id) }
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

    /** Back to the list. */
    fun close() {
        show(null)
        if (games == null) reload() else {
            loading?.cancel()
            isLoading = false
            error = null
        }
    }

    private fun show(id: Long?) {
        openId = id
        savedState["open"] = id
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
            // With these the site did nothing, and there is nothing to read.
            val isNotSent = failure?.problem in listOf(Problem.SIGNED_OUT, Problem.NO_CONNECTION, Problem.TOO_MANY_REQUESTS)
            if (!isNotSent) {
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
}
