package it.frumorn.tratto.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class ArchivioVerificheTest {
    @get:Rule val cartella = TemporaryFolder()

    private fun bozza() = Verifica(id = "", materia = " Fisica ", argomento = "Moto", data = "2026-12-15", durataMinuti = 60)

    @Test fun creaRileggeEModifica() {
        val radice = cartella.newFolder()
        val v = ArchivioVerifiche(radice).crea(bozza())
        val riletta = ArchivioVerifiche(radice).leggi(v.id)!!
        assertEquals("Fisica", riletta.materia)
        ArchivioVerifiche(radice).aggiorna(riletta.copy(argomento = "Energia"))
        assertEquals("Energia", ArchivioVerifiche(radice).elenco().single().argomento)
    }

    @Test fun allegatiSiAggiungonoETolgono() {
        val a = ArchivioVerifiche(cartella.newFolder())
        val v = a.crea(bozza())
        val con = a.aggiungiAllegato(v.id, TipoAllegato.ORIGINALE, "prova.pdf", "pdf") { it.write(1) }
        val file = a.file(v.id, con.allegati.single())
        assertTrue(file.exists())
        // Modificare i dati non deve perdere gli allegati.
        assertEquals(1, a.aggiorna(v.copy(note = "x")).allegati.size)
        assertTrue(a.togliAllegato(v.id, con.allegati.single().id).allegati.isEmpty())
        assertFalse(file.exists())
    }

    @Test fun copiaFallitaNonLasciaAvanzi() {
        val radice = cartella.newFolder()
        val a = ArchivioVerifiche(radice)
        val v = a.crea(bozza())
        val esito = runCatching { a.aggiungiAllegato(v.id, TipoAllegato.BIANCA, "x", "pdf") { throw IOException("disco") } }
        assertTrue(esito.isFailure)
        assertEquals(listOf("verifica.json"), File(radice, v.id).list()!!.toList())
    }

    @Test fun eliminaEDatiNonValidi() {
        val a = ArchivioVerifiche(cartella.newFolder())
        val v = a.crea(bozza())
        a.elimina(v.id)
        assertNull(a.leggi(v.id))
        assertTrue(runCatching { a.crea(bozza().copy(materia = "  ")) }.isFailure)
        assertTrue(runCatching { a.crea(bozza().copy(data = "31/12")) }.isFailure)
    }

    @Test fun unFileRovinatoNonBloccaLeAltre() {
        val radice = cartella.newFolder()
        val a = ArchivioVerifiche(radice)
        val rotta = a.crea(bozza())
        a.crea(bozza())
        File(radice, "${rotta.id}/verifica.json").writeText("{")
        assertEquals(1, a.elenco().size)
        assertTrue(File(radice, "${rotta.id}/verifica.json").exists())
    }
}
