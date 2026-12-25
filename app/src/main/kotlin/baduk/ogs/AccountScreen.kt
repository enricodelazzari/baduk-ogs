package baduk.ogs

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** What the user sees opening the app by itself: the account, and the way to [baduk], where the games are. */
@Composable
fun AccountScreen(model: AccountViewModel, baduk: Baduk, onOpenBaduk: () -> Unit, onOpenPage: (Uri) -> Any, onLicenses: () -> Unit) =
    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState())) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(14.dp)) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.displaySmall)
            model.error?.let { ErrorBand(it) }
            if (model.isSignedIn) {
                model.player?.let { Text(stringResource(R.string.signed_in_as, it.name), style = MaterialTheme.typography.titleMedium) }
                if (baduk == Baduk.READY) MainButton(stringResource(R.string.open_baduk), onClick = onOpenBaduk)
            } else {
                Text(stringResource(R.string.sign_in_details))
                val canSignIn = clientId.isNotEmpty()
                MainButton(stringResource(if (model.isLoading) R.string.signing_in else R.string.sign_in), canSignIn && !model.isLoading) {
                    model.startSignIn()?.let { onOpenPage(it) }
                }
                if (!canSignIn) Text(stringResource(R.string.cannot_sign_in))
                if (baduk == Baduk.READY) OutlineButton(R.string.open_baduk, Modifier.fillMaxWidth(), onClick = onOpenBaduk)
            }
            Text(
                stringResource(
                    when (baduk) {
                        Baduk.READY -> R.string.home
                        Baduk.OLD -> R.string.home_old_baduk
                        Baduk.MISSING -> R.string.home_no_baduk
                    },
                ),
            )
        }
        HorizontalDivider()
        if (model.isSignedIn) {
            WatchSwitch(R.string.tell_me, R.string.tell_me_details, model.isWatching, model.isWatchBlocked, model::watchTurns)
            HorizontalDivider()
            WatchSwitch(R.string.tell_chat, R.string.tell_chat_details, model.isWatchingChat, model.isChatBlocked, model::watchChat)
            HorizontalDivider()
            OutlineButton(R.string.sign_out, Modifier.fillMaxWidth().padding(16.dp), onClick = model::signOut)
            HorizontalDivider()
        }
        Text(
            stringResource(R.string.licenses),
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onLicenses).padding(16.dp, 18.dp),
            style = MaterialTheme.typography.titleMedium,
        )
        HorizontalDivider()
        Text(
            stringResource(R.string.unofficial),
            Modifier.padding(16.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }

@Composable
private fun MainButton(text: String, isEnabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 56.dp), isEnabled) { Text(text) }

@Composable
private fun WatchSwitch(title: Int, details: Int, isOn: Boolean, isBlocked: Boolean, onChange: (Boolean) -> Unit) = Column {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onChange(true) }
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(isOn, role = Role.Switch) { isWanted ->
                // Android asks the user only if they have not decided yet.
                if (isWanted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    onChange(isWanted)
                }
            }
            .padding(16.dp, 14.dp),
        Arrangement.spacedBy(14.dp),
        Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(details),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Switch(isOn, onCheckedChange = null)
    }
    if (isBlocked) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.notifications_blocked))
            OutlineButton(R.string.open_settings, Modifier.fillMaxWidth()) {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            }
        }
    }
}
