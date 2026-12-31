package it.frumorn.tratto.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.LocalDate
import java.util.UUID

enum class TipoAllegato(val nome: String) {
    ORIGINALE("Originale"), BIANCA("Versione bianca"), CORREZIONE("Correzione")
}

data class Allegato(val id: String, val tipo: TipoAllegato, val nome: String, val file: String)

data class Verifica(
    val id: String,
    val materia: String,
    val argomento: String = "",
    /** Data della prova in formato AAAA-MM-GG, o vuota. */
    val data: String = "",
    /** Durata prevista; 0 = non indicata. */
    val durataMinuti: Int = 0,
    val note: String = "",
    val creata: Long = 0L,
    val modificata: Long = 0L,
    val allegati: List<Allegato> = emptyList(),
)

/**
 * Le verifiche su disco: files/verifiche/<id>/verifica.json piu' gli allegati accanto.
 * Stanno fuori da files/tratto di proposito: note, backup e ripristino non le toccano.
 * Tutti i metodi fanno I/O: vanno chiamati fuori dal thread principale.
 */
class ArchivioVerifiche(private val radice: File) {

    fun elenco(): List<Verifica> = synchronized(BLOCCO) {
        radice.listFiles()?.filter { it.isDirectory }?.mapNotNull { leggi(it.name) }.orEmpty()
            .sortedWith(compareByDescending<Verifica> { it.data }.thenByDescending { it.creata })
    }

    /** La verifica, o null se non c'e' o il file non si legge (che resta dov'e'). */
    fun leggi(id: String): Verifica? = synchronized(BLOCCO) {
        if (!Archivio.idSicuro(id)) return@synchronized null
        val f = File(radice, "$id/$NOME_FILE")
        if (!f.isFile || f.length() > MAX_JSON) return@synchronized null
        runCatching { daJson(id, JSONObject(f.readText())) }.getOrNull()
    }

    fun crea(bozza: Verifica): Verifica = synchronized(BLOCCO) {
        val ora = System.currentTimeMillis()
        val v = pulita(bozza).copy(id = nuovoId(), creata = ora, modificata = ora, allegati = emptyList())
        scrivi(v)
        v
    }

    /** Cambia i dati descrittivi; gli allegati restano quelli su disco. */
    fun aggiorna(modifica: Verifica): Verifica = synchronized(BLOCCO) {
        val vecchia = leggi(modifica.id) ?: throw IOException("La verifica non esiste più.")
        val v = pulita(modifica).copy(
            id = vecchia.id, creata = vecchia.creata, modificata = System.currentTimeMillis(), allegati = vecchia.allegati,
        )
        scrivi(v)
        v
    }

    /** Copia un file nella verifica. [copia] scrive il contenuto; se fallisce non resta niente. */
    fun aggiungiAllegato(id: String, tipo: TipoAllegato, nome: String, estensione: String, copia: (OutputStream) -> Unit): Verifica =
        synchronized(BLOCCO) {
            val v = leggi(id) ?: throw IOException("La verifica non esiste più.")
            require(estensione in ESTENSIONI) { "Formato non supportato" }
            val idAllegato = nuovoId()
            val file = "$idAllegato.$estensione"
            val dest = File(radice, "$id/$file")
            val tmp = File(dest.path + ".tmp")
            try {
                tmp.outputStream().use { copia(it) }
                if (tmp.length() == 0L) throw IOException("Il file è vuoto.")
                if (!tmp.renameTo(dest)) throw IOException("Impossibile salvare l'allegato.")
                val nuova = v.copy(
                    modificata = System.currentTimeMillis(),
                    allegati = v.allegati + Allegato(idAllegato, tipo, nome.take(120), file),
                )
                scrivi(nuova)
                nuova
            } catch (e: Exception) {
                dest.delete()
                throw e
            } finally {
                tmp.delete()
            }
        }

    fun togliAllegato(id: String, idAllegato: String): Verifica = synchronized(BLOCCO) {
        val v = leggi(id) ?: throw IOException("La verifica non esiste più.")
        val a = v.allegati.find { it.id == idAllegato } ?: return@synchronized v
        val nuova = v.copy(modificata = System.currentTimeMillis(), allegati = v.allegati - a)
        // Prima l'elenco, poi il file: un'interruzione lascia al massimo un file in piu'.
        scrivi(nuova)
        File(radice, "$id/${a.file}").delete()
        nuova
    }

    fun elimina(id: String): Unit = synchronized(BLOCCO) {
        if (!Archivio.idSicuro(id)) return@synchronized
        val cartella = File(radice, id)
        if (cartella.exists() && !cartella.deleteRecursively()) throw IOException("Impossibile eliminare la verifica.")
    }

    fun file(id: String, a: Allegato): File {
        require(Archivio.idSicuro(id) && fileValido(a.file)) { "Percorso non valido" }
        return File(radice, "$id/${a.file}")
    }

    private fun scrivi(v: Verifica) {
        val allegati = JSONArray()
        for (a in v.allegati) {
            allegati.put(JSONObject().put("id", a.id).put("tipo", a.tipo.name).put("nome", a.nome).put("file", a.file))
        }
        val o = JSONObject().put("versione", 1).put("materia", v.materia).put("argomento", v.argomento)
            .put("data", v.data).put("durata", v.durataMinuti).put("note", v.note)
            .put("creata", v.creata).put("modificata", v.modificata).put("allegati", allegati)
        scriviAtomico(File(radice, "${v.id}/$NOME_FILE"), o.toString().toByteArray())
    }

    private fun daJson(id: String, o: JSONObject): Verifica {
        require(o.optInt("versione", 0) == 1) { "Versione sconosciuta" }
        val a = o.optJSONArray("allegati") ?: JSONArray()
        val allegati = (0 until a.length()).mapNotNull { i ->
            val x = a.optJSONObject(i) ?: return@mapNotNull null
            val tipo = TipoAllegato.entries.find { it.name == x.optString("tipo") } ?: return@mapNotNull null
            val file = x.optString("file")
            if (!fileValido(file)) null else Allegato(x.optString("id"), tipo, x.optString("nome"), file)
        }
        return Verifica(
            id, o.optString("materia"), o.optString("argomento"), o.optString("data"), o.optInt("durata"),
            o.optString("note"), o.optLong("creata"), o.optLong("modificata"), allegati,
        )
    }

    private fun pulita(v: Verifica): Verifica {
        val materia = v.materia.trim()
        require(materia.isNotEmpty()) { "Scrivi la materia." }
        val data = v.data.trim()
        require(data.isEmpty() || runCatching { LocalDate.parse(data) }.isSuccess) { "Data non valida." }
        require(v.durataMinuti in 0..600) { "La durata va da 0 a 600 minuti." }
        return v.copy(materia = materia.take(80), argomento = v.argomento.trim().take(160), data = data, note = v.note.take(4000))
    }

    companion object {
        val ESTENSIONI = setOf("pdf", "jpg", "png", "webp")
        private const val NOME_FILE = "verifica.json"
        private const val MAX_JSON = 1L shl 20
        private val BLOCCO = Any()
        private fun nuovoId() = UUID.randomUUID().toString().replace("-", "").take(16)
        private fun fileValido(f: String) =
            f.substringAfterLast('.', "") in ESTENSIONI && Archivio.idSicuro(f.substringBeforeLast('.'))
    }
}
