package com.pocketsound.app.ui.onboarding

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pocketsound.app.R
import com.pocketsound.app.ui.settings.REPO_URL

/** First-run intro: what the app does, how to set up the PC, and the notification permission. */
@Composable
fun OnboardingScreen(onDone: () -> Unit) {
    val needsNotificationPage = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val pageCount = if (needsNotificationPage) 3 else 2
    var page by rememberSaveable { mutableIntStateOf(0) }
    val uri = LocalUriHandler.current
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onDone() }

    BackHandler(enabled = page > 0) { page-- }

    // Content scrolls (large fonts, small screens); the buttons stay at the bottom.
    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Text(
                stringResource(R.string.onb_step, page + 1, pageCount),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
            Column(
                Modifier.widthIn(max = 520.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (page) {
                    0 -> {
                        Image(
                            painterResource(R.drawable.brand_logo),
                            contentDescription = null,
                            modifier = Modifier.size(160.dp),
                        )
                        Title(stringResource(R.string.onb_welcome_title))
                        Body(stringResource(R.string.onb_welcome_body))
                    }
                    1 -> {
                        Title(stringResource(R.string.onb_pc_title))
                        Step(1, stringResource(R.string.onb_pc_step1))
                        Step(2, stringResource(R.string.onb_pc_step2))
                        Step(3, stringResource(R.string.onb_pc_step3))
                        TextButton(onClick = { uri.openUri("$REPO_URL#building") }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.onb_pc_link))
                        }
                    }
                    else -> {
                        Title(stringResource(R.string.onb_notif_title))
                        Body(stringResource(R.string.onb_notif_body))
                    }
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().widthIn(max = 520.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val last = page == pageCount - 1
            if (!last) {
                TextButton(onClick = onDone, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.onb_skip))
                }
            }
            if (last && needsNotificationPage) {
                OutlinedButton(onClick = onDone, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.onb_not_now))
                }
                Button(
                    onClick = { notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.onb_allow)) }
            } else {
                Button(onClick = { if (last) onDone() else page++ }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(if (last) R.string.onb_start else R.string.onb_next))
                }
            }
        }
    }
}

@Composable
private fun Title(text: String) = Text(
    text,
    style = MaterialTheme.typography.headlineMedium,
    textAlign = TextAlign.Center,
    modifier = Modifier.semantics { heading() },
)

@Composable
private fun Body(text: String) = Text(
    text,
    style = MaterialTheme.typography.bodyLarge,
    textAlign = TextAlign.Center,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun Step(n: Int, text: String) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.Top) {
        // Grows with the font size instead of clipping the number.
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.sizeIn(minWidth = 32.dp, minHeight = 32.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(n.toString(), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(6.dp))
            }
        }
        Spacer(Modifier.size(16.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
    }
}
