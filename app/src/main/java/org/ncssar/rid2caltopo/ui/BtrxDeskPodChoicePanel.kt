package org.ncssar.rid2caltopo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodChoice
import org.ncssar.rid2caltopo.btrx.BtrxManager

/**
 * The Desk Pod choice, over the map: a small card at the bottom, never a dialog, so the map
 * stays usable. The same card is shown at the top of the Desk Pod screen. It stays until
 * the operator answers; the list is the scan snapshot and is not re-sorted.
 */
@Composable
fun BtrxDeskPodChoiceHost() {
    val s by BtrxManager.snapshot.collectAsState()
    val card = s.deskPodChoice ?: return
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(bottom = 8.dp), contentAlignment = Alignment.BottomCenter) {
        BtrxDeskPodChoiceCard(card, Modifier.widthIn(max = 460.dp).padding(horizontal = 12.dp))
    }
}

/** Yes/No for one Desk Pod, or one row per Desk Pod plus None. */
@Composable
fun BtrxDeskPodChoiceCard(card: BtrxDeskPodChoice.Card, modifier: Modifier = Modifier) {
    Surface(
        modifier,
        shape = RoundedCornerShape(12.dp),
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val single = card.singleText
            if (single != null) {
                Text(single, style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { BtrxManager.acceptDeskPod() }) { Text(BtrxDeskPodChoice.YES) }
                    OutlinedButton(onClick = { BtrxManager.declineDeskPod() }) { Text(BtrxDeskPodChoice.NO) }
                }
            } else {
                Text(BtrxDeskPodChoice.WHICH, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                card.rows.forEach { row ->
                    TextButton(
                        onClick = { BtrxManager.chooseDeskPod(row.id) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(row.text, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Start)
                    }
                }
                OutlinedButton(onClick = { BtrxManager.declineDeskPod() }) { Text(BtrxDeskPodChoice.NONE) }
            }
        }
    }
}
