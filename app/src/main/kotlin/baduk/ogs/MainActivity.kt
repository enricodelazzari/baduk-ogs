package baduk.ogs

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

const val PICK_GAMES = "baduk.ogs.PICK_GAMES"
const val SIGN_IN = "baduk.ogs.SIGN_IN"

/** Baduk opens it to choose finished games, or to sign in; opened by itself, it shows the account. */
class MainActivity : ComponentActivity() {

    private val model: PickViewModel by viewModels()
    private val accountModel: AccountViewModel by viewModels()
    private val isPicking get() = intent.action == PICK_GAMES

    private var baduk by mutableStateOf(Baduk.MISSING)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Otherwise Android draws a white strip behind its three buttons.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        val inBaduk = intent.getLongArrayExtra("gameIds")?.toSet().orEmpty()
        if (isPicking && savedInstanceState == null) model.forgetOldFiles()
        if (savedInstanceState == null) signInForBaduk()
        setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize()) {
                    var readingLicenses by rememberSaveable { mutableStateOf(false) }
                    when {
                        isPicking -> {
                            PickScreen(model, inBaduk, onCancel = ::finish)
                            LaunchedEffect(model.answer) {
                                model.answer?.let {
                                    setResult(RESULT_OK, it)
                                    finish()
                                }
                            }
                        }
                        readingLicenses -> LicensesScreen { readingLicenses = false }
                        else -> {
                            AccountScreen(accountModel, baduk, ::goToBaduk, ::openPage) { readingLicenses = true }
                            LaunchedEffect(accountModel.isBackToBaduk) {
                                if (!accountModel.isBackToBaduk) return@LaunchedEffect
                                accountModel.isBackToBaduk = false
                                goToBaduk()
                            }
                        }
                    }
                }
            }
        }
    }

    /** Baduk only shows its own screens: from here the browser opens at once. */
    private fun signInForBaduk() {
        if (intent.action != SIGN_IN) return
        if (accountModel.isSignedIn) goToBaduk()
        else if (clientId.isEmpty() || accountModel.startSignIn(isForBaduk = true)?.let(::openPage) != true) return
        finish()
    }

    private fun goToBaduk() {
        openBaduk(this, 0)?.let(::startActivity)
    }

    /** In the browser; returns whether there is one. */
    private fun openPage(page: Uri): Boolean = try {
        startActivity(Intent(Intent.ACTION_VIEW, page).addCategory(Intent.CATEGORY_BROWSABLE))
        true
    } catch (_: ActivityNotFoundException) {
        accountModel.failToOpenBrowser()
        false
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        signInForBaduk()
    }

    override fun onResume() {
        super.onResume()
        baduk = findBaduk(this)
        if (!isPicking) accountModel.resume()
    }
}

/** The licenses of the libraries and the font, which must come with the app. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LicensesScreen(onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val assets = LocalContext.current.assets
    // In paragraphs, because a single text this long would be slow to show.
    val paragraphs = remember { assets.open("licenses.txt").bufferedReader().use { it.readText() }.split("\n\n") }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.licenses)) },
                navigationIcon = {
                    IconButton(onClose) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding), contentPadding = PaddingValues(horizontal = 16.dp)) {
            items(paragraphs) {
                Text(it, Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
