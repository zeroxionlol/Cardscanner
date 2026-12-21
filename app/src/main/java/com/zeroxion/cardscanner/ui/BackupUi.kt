package com.zeroxion.cardscanner.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zeroxion.cardscanner.BackupState
import com.zeroxion.cardscanner.MainViewModel
import com.zeroxion.cardscanner.data.ImportPreview
import java.time.LocalDate

private const val ZIP = "application/zip"

/** Manche Dateimanager und Cloud-Speicher melden ZIP-Dateien unter anderen Typen. */
private val importTypes = arrayOf(ZIP, "application/x-zip-compressed", "application/octet-stream")

/** Auswahl zwischen Export und Import, Fortschritt und die Rückfrage vor dem Import. */
@Composable
fun BackupUi(vm: MainViewModel, showSheet: Boolean, canExport: Boolean, onDismissSheet: () -> Unit) {
    val state by vm.backup.collectAsStateWithLifecycle()
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ZIP)) { uri ->
        if (uri != null) vm.exportTo(uri)
    }
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.openImport(uri)
    }

    if (showSheet) {
        BackupSheet(
            canExport = canExport,
            onExport = {
                onDismissSheet()
                export.launch("Kartenscanner-${LocalDate.now()}.zip")
            },
            onImport = {
                onDismissSheet()
                importPicker.launch(importTypes)
            },
            onDismiss = onDismissSheet,
        )
    }

    when (val s = state) {
        BackupState.Idle -> Unit
        is BackupState.Working -> AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            text = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                    Text(s.step)
                }
            },
        )
        is BackupState.Confirm -> ImportDialog(
            preview = s.preview,
            unreadable = s.file.unreadable,
            lostPhotos = s.file.lostPhotos,
            onImport = vm::confirmImport,
            onCancel = vm::cancelImport,
        )
    }
}

@Composable
private fun BackupSheet(canExport: Boolean, onExport: () -> Unit, onImport: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 32.dp)) {
            Text("Sammlung sichern", style = MaterialTheme.typography.titleLarge)
            Text(
                "Der Export legt alle Karten, Fotos, Kategorien und Binder in eine Datei. " +
                    "Bewahre sie außerhalb des Handys auf, zum Beispiel in deiner Cloud.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onExport,
                enabled = canExport,
                shape = RoundedCornerShape(50),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("In Datei exportieren") }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onImport,
                shape = RoundedCornerShape(50),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Aus Datei importieren") }
        }
    }
}

/** Rückfrage vor dem Import. Ersetzt wird nur, wenn der Nutzer ausdrücklich „Vorhandenes ersetzen“ wählt. */
@Composable
private fun ImportDialog(
    preview: ImportPreview,
    unreadable: Int,
    lostPhotos: Int,
    onImport: (replace: Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Sicherung importieren?") },
        text = { Text(importSummary(preview, unreadable, lostPhotos)) },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                if (preview.hasConflicts) {
                    if (preview.hasNew) {
                        TextButton(onClick = { onImport(false) }) { Text("Nur Neues hinzufügen") }
                    }
                    TextButton(onClick = { onImport(true) }) {
                        Text("Vorhandenes ersetzen", color = MaterialTheme.colorScheme.error)
                    }
                } else {
                    TextButton(onClick = { onImport(false) }) { Text("Importieren") }
                }
                TextButton(onClick = onCancel) { Text("Abbrechen") }
            }
        },
    )
}

internal fun importSummary(preview: ImportPreview, unreadable: Int, lostPhotos: Int): String = buildList {
    fun count(n: Int, one: String, many: String) = if (n == 1) "1 $one" else "$n $many"

    add("Neu: " + listOf(
        count(preview.newCards, "Karte", "Karten"),
        count(preview.newGroups, "Kategorie", "Kategorien"),
        count(preview.newBinders, "Binder", "Binder"),
    ).joinToString(", ") + ".")
    if (preview.missingPhotos > 0) {
        add("Fehlende Fotos, die zurückkommen: ${preview.missingPhotos}.")
    }
    if (preview.sameCards > 0) add("Schon vorhanden und gleich: ${count(preview.sameCards, "Karte", "Karten")}.")
    if (preview.hasConflicts) {
        val changed = listOfNotNull(
            preview.changedCards.takeIf { it > 0 }?.let { count(it, "Karte", "Karten") },
            preview.changedBinders.takeIf { it > 0 }?.let { count(it, "Binder", "Binder") },
        ).joinToString(" und ")
        add(
            "Schon vorhanden, aber in der Datei anders: $changed. " +
                "Beim Ersetzen gehen deine Änderungen daran verloren.",
        )
    }
    if (unreadable > 0) add("Nicht lesbar und ausgelassen: ${count(unreadable, "Eintrag", "Einträge")}.")
    if (lostPhotos > 0) {
        add("In der Datei fehlen ${count(lostPhotos, "Foto", "Fotos")}. Vielleicht wurde sie nicht vollständig kopiert.")
    }
}.joinToString("\n\n")
