package it.frumorn.tratto.ui.verifiche

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import it.frumorn.tratto.data.Allegato
import it.frumorn.tratto.data.ArchivioVerifiche
import it.frumorn.tratto.data.TipoAllegato
import it.frumorn.tratto.data.Verifica
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private const val MAX_ALLEGATO = 100L shl 20
private val DATA_IT = DateTimeFormatter.ofPattern("dd/MM/yyyy")

private fun dataLeggibile(iso: String) = runCatching { LocalDate.parse(iso).format(DATA_IT) }.getOrDefault("")

/** La sezione Verifiche: tutta locale, senza rete. */
@Composable
fun SchermataVerifiche() {
    val contesto = LocalContext.current
    val archivio = remember { ArchivioVerifiche(File(contesto.filesDir, "verifiche")) }
    val scope = rememberCoroutineScope()
    var elenco by remember { mutableStateOf<List<Verifica>?>(null) }
    var apertaId by rememberSaveable { mutableStateOf<String?>(null) }
    var inModifica by remember { mutableStateOf<Verifica?>(null) }
    var daEliminare by remember { mutableStateOf<Verifica?>(null) }
    var allegatoDaTogliere by remember { mutableStateOf<Allegato?>(null) }
    var visto by remember { mutableStateOf<Allegato?>(null) }
    var tipoScelto by rememberSaveable { mutableStateOf(TipoAllegato.ORIGINALE.name) }
    var destinazione by rememberSaveable { mutableStateOf<String?>(null) }
    var errore by remember { mutableStateOf<String?>(null) }
    var occupato by remember { mutableStateOf(false) }

    fun esegui(azione: () -> Unit, dopo: () -> Unit = {}) {
        if (occupato) return
        occupato = true
        scope.launch {
            val esito = runCatching { withContext(Dispatchers.IO) { azione() } }
            elenco = withContext(Dispatchers.IO) { archivio.elenco() }
            occupato = false
            esito.onSuccess { errore = null; dopo() }.onFailure { errore = it.message ?: "Operazione non riuscita." }
        }
    }

    LaunchedEffect(Unit) { elenco = withContext(Dispatchers.IO) { archivio.elenco() } }

    val scegli = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val id = destinazione
        if (uri != null && id != null) {
            val app = contesto.applicationContext
            val tipo = TipoAllegato.valueOf(tipoScelto)
            esegui({
                val estensione = when (app.contentResolver.getType(uri)) {
                    "application/pdf" -> "pdf"
                    "image/jpeg" -> "jpg"
                    "image/png" -> "png"
                    "image/webp" -> "webp"
                    else -> throw IOException("Scegli un PDF o un'immagine JPG, PNG o WebP.")
                }
                val nome = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Allegato"
                archivio.aggiungiAllegato(id, tipo, nome, estensione) { uscita ->
                    val entrata = app.contentResolver.openInputStream(uri) ?: throw IOException("Non riesco a leggere il file.")
                    entrata.use { e ->
                        val buffer = ByteArray(64 * 1024)
                        var totale = 0L
                        while (true) {
                            val n = e.read(buffer)
                            if (n < 0) break
                            totale += n
                            if (totale > MAX_ALLEGATO) throw IOException("Il file supera 100 MB.")
                            uscita.write(buffer, 0, n)
                        }
                    }
                }
            })
        }
    }

    val aperta = elenco?.find { it.id == apertaId }
    BackHandler(enabled = aperta != null) { apertaId = null }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        errore?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        if (aperta == null) {
            item { Button(onClick = { errore = null; inModifica = Verifica(id = "", materia = "") }) { Text("Nuova verifica") } }
            if (elenco?.isEmpty() == true) item {
                Text("Nessuna verifica. Restano solo su questo dispositivo.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(elenco.orEmpty(), key = { it.id }) { v ->
                Card(onClick = { errore = null; apertaId = v.id }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(v.materia, style = MaterialTheme.typography.titleMedium)
                        val sotto = listOf(v.argomento, dataLeggibile(v.data)).filter { it.isNotBlank() }.joinToString(" · ")
                        if (sotto.isNotEmpty()) Text(sotto, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        } else {
            item {
                TextButton(onClick = { apertaId = null }) { Text("‹ Tutte le verifiche") }
                Text(aperta.materia, style = MaterialTheme.typography.headlineSmall)
                if (aperta.argomento.isNotBlank()) Text(aperta.argomento, style = MaterialTheme.typography.titleMedium)
                if (aperta.data.isNotBlank()) Text("Data: ${dataLeggibile(aperta.data)}")
                if (aperta.durataMinuti > 0) Text("Durata prevista: ${aperta.durataMinuti} minuti")
                if (aperta.note.isNotBlank()) Text(aperta.note, modifier = Modifier.padding(top = 8.dp))
                Row {
                    TextButton(onClick = { inModifica = aperta }) { Text("Modifica") }
                    TextButton(onClick = { daEliminare = aperta }) { Text("Elimina", color = MaterialTheme.colorScheme.error) }
                }
            }
            for (tipo in TipoAllegato.entries) {
                item(key = tipo.name) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(tipo.nome, style = MaterialTheme.typography.titleMedium)
                        TextButton(enabled = !occupato, onClick = {
                            tipoScelto = tipo.name
                            destinazione = aperta.id
                            scegli.launch(arrayOf("application/pdf", "image/jpeg", "image/png", "image/webp"))
                        }) { Text("Aggiungi file") }
                    }
                }
                items(aperta.allegati.filter { it.tipo == tipo }, key = { it.id }) { a ->
                    Card(onClick = { visto = a }, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(a.nome, modifier = Modifier.weight(1f).padding(vertical = 12.dp))
                            TextButton(onClick = { allegatoDaTogliere = a }) { Text("Togli") }
                        }
                    }
                }
            }
        }
    }

    inModifica?.let { v ->
        ModuloVerifica(v, errore, onAnnulla = { inModifica = null; errore = null }) { nuova ->
            var id = nuova.id
            esegui(
                { id = if (nuova.id.isEmpty()) archivio.crea(nuova).id else archivio.aggiorna(nuova).id },
                { inModifica = null; apertaId = id },
            )
        }
    }
    daEliminare?.let { v ->
        Conferma("Eliminare la verifica?", "Si cancellano per sempre anche i file allegati.", { daEliminare = null }) {
            daEliminare = null
            esegui({ archivio.elimina(v.id) }, { apertaId = null })
        }
    }
    val a = allegatoDaTogliere
    if (a != null && aperta != null) {
        Conferma("Togliere il file?", "La copia salvata in Virgola viene cancellata.", { allegatoDaTogliere = null }) {
            allegatoDaTogliere = null
            esegui({ archivio.togliAllegato(aperta.id, a.id) })
        }
    }
    val v = visto
    if (v != null && aperta != null) Visore(v.nome, archivio.file(aperta.id, v)) { visto = null }
}

@Composable
private fun ModuloVerifica(iniziale: Verifica, errore: String?, onAnnulla: () -> Unit, onSalva: (Verifica) -> Unit) {
    var materia by rememberSaveable { mutableStateOf(iniziale.materia) }
    var argomento by rememberSaveable { mutableStateOf(iniziale.argomento) }
    var data by rememberSaveable { mutableStateOf(dataLeggibile(iniziale.data)) }
    var durata by rememberSaveable { mutableStateOf(if (iniziale.durataMinuti > 0) iniziale.durataMinuti.toString() else "") }
    var note by rememberSaveable { mutableStateOf(iniziale.note) }

    val dataIso = if (data.isBlank()) "" else runCatching { LocalDate.parse(data.trim(), DATA_IT).toString() }.getOrNull()
    val minuti = if (durata.isBlank()) 0 else durata.toIntOrNull()?.takeIf { it in 0..600 }

    AlertDialog(
        onDismissRequest = onAnnulla,
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(if (iniziale.id.isEmpty()) "Nuova verifica" else "Modifica verifica") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(materia, { materia = it }, label = { Text("Materia") }, singleLine = true)
                OutlinedTextField(argomento, { argomento = it }, label = { Text("Argomento") }, singleLine = true)
                OutlinedTextField(data, { data = it }, label = { Text("Data (gg/mm/aaaa)") }, singleLine = true, isError = dataIso == null)
                OutlinedTextField(
                    durata, { durata = it }, label = { Text("Durata in minuti") }, singleLine = true, isError = minuti == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedTextField(note, { note = it }, label = { Text("Note") }, minLines = 3)
                errore?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = materia.isNotBlank() && dataIso != null && minuti != null,
                onClick = {
                    onSalva(iniziale.copy(materia = materia, argomento = argomento, data = dataIso!!, durataMinuti = minuti!!, note = note))
                },
            ) { Text("Salva") }
        },
        dismissButton = { TextButton(onClick = onAnnulla) { Text("Annulla") } },
    )
}

@Composable
private fun Conferma(titolo: String, testo: String, onAnnulla: () -> Unit, onSi: () -> Unit) {
    AlertDialog(
        onDismissRequest = onAnnulla,
        title = { Text(titolo) },
        text = { Text(testo) },
        confirmButton = { TextButton(onClick = onSi) { Text("Elimina", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onAnnulla) { Text("Annulla") } },
    )
}

private const val LARGHEZZA = 1400
private val unaPagina = Mutex()

private fun pagine(file: File): Int = if (file.extension != "pdf") 1 else
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd -> PdfRenderer(fd).use { it.pageCount } }

private fun disegna(file: File, pagina: Int): Bitmap {
    if (file.extension != "pdf") {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { d, info, _ ->
            val lato = maxOf(info.size.width, info.size.height)
            if (lato > 2048) d.setTargetSampleSize((lato + 2047) / 2048)
        }
    }
    return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        PdfRenderer(fd).use { r ->
            r.openPage(pagina).use { p ->
                val altezza = (LARGHEZZA.toLong() * p.height / p.width).toInt().coerceIn(1, 4096)
                Bitmap.createBitmap(LARGHEZZA, altezza, Bitmap.Config.ARGB_8888).also {
                    it.eraseColor(android.graphics.Color.WHITE)
                    p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
        }
    }
}

/** Sola lettura: l'originale non si modifica. */
@Composable
private fun Visore(nome: String, file: File, onChiudi: () -> Unit) {
    Dialog(onDismissRequest = onChiudi, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            val totale by produceState<Int?>(null, file) {
                value = withContext(Dispatchers.IO) { runCatching { pagine(file) }.getOrDefault(0) }
            }
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    TextButton(onClick = onChiudi) { Text("Chiudi") }
                    Text(nome, style = MaterialTheme.typography.titleMedium)
                    if (totale == 0) Text("Il file non si può aprire.", color = MaterialTheme.colorScheme.error)
                }
                items(totale ?: 0) { i ->
                    val immagine by produceState<Result<Bitmap>?>(null, file, i) {
                        // Una pagina alla volta: PdfRenderer e la memoria non amano il parallelo.
                        value = unaPagina.withLock { withContext(Dispatchers.IO) { runCatching { disegna(file, i) } } }
                    }
                    val bmp = immagine?.getOrNull()
                    if (bmp != null) {
                        Image(bmp.asImageBitmap(), "Pagina ${i + 1}", Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
                    } else {
                        Text(if (immagine == null) "Carico la pagina ${i + 1}…" else "Pagina ${i + 1} non leggibile.")
                    }
                }
            }
        }
    }
}
