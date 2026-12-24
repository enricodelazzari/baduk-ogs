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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

const val PICK_GAMES = "baduk.ogs.PICK_GAMES"
private const val BADUK = "io.github.enricodelazzari.baduk"

/** Baduk opens it to choose finished games; opened by itself, it shows the games in progress. */
class MainActivity : ComponentActivity() {

    private val model: PickViewModel by viewModels()
    private val accountModel: AccountViewModel by viewModels()
    private val isPicking get() = intent.action == PICK_GAMES

    /** What opens Baduk, or null when it is not installed. */
    private var baduk by mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Otherwise Android draws a white strip behind its three buttons.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        val inBaduk = intent.getLongArrayExtra("gameIds")?.toSet().orEmpty()
        if (isPicking && savedInstanceState == null) model.forgetOldFiles()
        if (!isPicking && savedInstanceState == null) openGame(intent)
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
                        else -> AccountScreen(accountModel, ::openPage) {
                            HomeLinks(baduk?.let { { startActivity(it) } }) { readingLicenses = true }
                        }
                    }
                }
            }
        }
    }

    /** In the browser. */
    private fun openPage(page: Uri) = try {
        startActivity(Intent(Intent.ACTION_VIEW, page).addCategory(Intent.CATEGORY_BROWSABLE))
    } catch (_: ActivityNotFoundException) {
        accountModel.failToOpenBrowser()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!isPicking) openGame(intent)
    }

    /** From the notification. */
    private fun openGame(intent: Intent) {
        if (intent.hasExtra(GAME_EXTRA)) accountModel.openFromNotification(intent.getLongExtra(GAME_EXTRA, 0))
    }

    override fun onResume() {
        super.onResume()
        baduk = packageManager.getLaunchIntentForPackage(BADUK)
        if (!isPicking) accountModel.resume()
    }

    override fun onStop() {
        super.onStop()
        if (!isPicking && !isChangingConfigurations) accountModel.leave()
    }
}

/** What is at the end of the first screen; [onOpenBaduk] is null when Baduk is not installed. */
@Composable
private fun HomeLinks(onOpenBaduk: (() -> Unit)?, onLicenses: () -> Unit) = Column {
    Column(Modifier.padding(16.dp), Arrangement.spacedBy(14.dp)) {
        Text(stringResource(if (onOpenBaduk != null) R.string.home else R.string.home_no_baduk))
        if (onOpenBaduk != null) OutlineButton(R.string.open_baduk, Modifier.fillMaxWidth(), onClick = onOpenBaduk)
        Text(
            stringResource(R.string.unofficial),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    HorizontalDivider()
    Text(
        stringResource(R.string.licenses),
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onLicenses).padding(16.dp, 18.dp),
        style = MaterialTheme.typography.titleMedium,
    )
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
