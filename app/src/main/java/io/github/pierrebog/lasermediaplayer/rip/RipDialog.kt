package io.github.pierrebog.lasermediaplayer.rip

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.pierrebog.lasermediaplayer.R

/** FireDVD: the CD rip's progress, its result or its error. */
@Composable
fun RipDialog(status: Ripper.Status) {
    when (status) {
        Ripper.Status.Idle -> {}
        is Ripper.Status.Working -> AlertDialog(
            onDismissRequest = {},
            title = { Text("Ripping to server  ${status.percent}%") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(status.text)
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { status.percent / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = Ripper::cancel) { Text(stringResource(R.string.cancel)) }
            },
        )
        is Ripper.Status.Done, is Ripper.Status.Failed -> AlertDialog(
            onDismissRequest = Ripper::dismiss,
            title = { Text(if (status is Ripper.Status.Done) "Done" else "Couldn't finish") },
            text = { Text(if (status is Ripper.Status.Done) status.text else (status as Ripper.Status.Failed).text) },
            confirmButton = {
                TextButton(onClick = Ripper::dismiss) { Text(stringResource(android.R.string.ok)) }
            },
        )
    }
}
