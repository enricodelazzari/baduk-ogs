package baduk.ogs

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Who the user is on OGS, and whether they want to be told of their turns. The games are in Baduk. */
class AccountViewModel(application: Application) : AndroidViewModel(application) {

    private val account = Account(application)
    private val watch = TurnWatch(application)

    var isSignedIn by mutableStateOf(account.isSignedIn)
        private set

    /** Null until the site says who the user is. */
    var player by mutableStateOf<Player?>(null)
        private set
    var isLoading by mutableStateOf(false)
        private set
    var error by mutableStateOf<Failure?>(null)
        private set

    /** The user began to sign in from Baduk, and it is done. */
    var isBackToBaduk by mutableStateOf(false)

    var isWatching by mutableStateOf(watch.isOn)
        private set

    /** Whether the settings of the phone do not let the app tell them. */
    var isWatchBlocked by mutableStateOf(false)
        private set

    /** The same, for what the opponents write. */
    var isWatchingChat by mutableStateOf(watch.isChatOn)
        private set
    var isChatBlocked by mutableStateOf(false)
        private set

    /** Each time the app comes on screen. */
    fun resume() {
        // Baduk may have changed them.
        isSignedIn = account.isSignedIn
        isWatching = watch.isOn
        isWatchingChat = watch.isChatOn
        if (!isSignedIn) player = null
        if (!isLoading && (account.hasAnswer || isSignedIn && player == null)) load()
        watch.schedule(isSignedIn)
        // Or, if the user refused it just now, still until it is allowed.
        isWatchBlocked = watch.isBlocked && (isWatching || isWatchBlocked)
        isChatBlocked = watch.isChatBlocked && (isWatchingChat || isChatBlocked)
    }

    private fun load() {
        isLoading = true
        error = null
        viewModelScope.launch {
            try {
                if (account.hasAnswer) {
                    val isForBaduk = withContext(Dispatchers.IO) { account.finishSignIn() }
                    isSignedIn = account.isSignedIn
                    watch.schedule(isSignedIn)
                    isBackToBaduk = isForBaduk
                }
                if (isSignedIn) player = withContext(Dispatchers.IO) { account.me() }
            } catch (e: OgsException) {
                isSignedIn = account.isSignedIn
                error = Failure(e)
            }
            isLoading = false
        }
    }

    fun startSignIn(isForBaduk: Boolean = false): Uri? = try {
        error = null
        account.startSignIn(isForBaduk)
    } catch (e: OgsException) {
        error = Failure(e)
        null
    }

    fun failToOpenBrowser() {
        error = Failure(R.string.no_browser, null)
    }

    fun signOut() {
        val revoke = account.signOut()
        watch.forget()
        isWatching = false
        isWatchBlocked = false
        isWatchingChat = false
        isChatBlocked = false
        isSignedIn = false
        player = null
        error = null
        viewModelScope.launch(Dispatchers.IO) {
            try {
                revoke()
            } catch (_: OgsException) {
                // The tokens are forgotten here in any case.
            }
        }
    }

    /** After asking the permission, if Android needs it. */
    fun watchTurns(isWanted: Boolean) {
        isWatchBlocked = isWanted && watch.isBlocked
        isWatching = isWanted && !isWatchBlocked
        if (isWatching) watch.turnOn() else watch.turnOff()
    }

    /** As [watchTurns]. */
    fun watchChat(isWanted: Boolean) {
        isChatBlocked = isWanted && watch.isChatBlocked
        isWatchingChat = isWanted && !isChatBlocked
        watch.turnChat(isWatchingChat)
    }
}
