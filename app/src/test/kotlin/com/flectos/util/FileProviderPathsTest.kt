package com.flectos.util

import android.content.Context
import androidx.core.content.FileProvider
import java.io.File
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * FL-83: la root del FileProvider che copre `drive_preview/`.
 *
 * `DriveViewModel.openPreview` decifra il file in `cacheDir/drive_preview/`, ma
 * `file_paths.xml` dichiarava la sola root `enc_media/`: `getUriForFile` lanciava
 * `IllegalArgumentException`, l'eccezione finiva in un `runCatching` senza
 * `onFailure`, e «apri con app esterna» restava un no-op silenzioso.
 *
 * I due test usano il VERO `file_paths.xml` e il VERO `FileProvider`, letti dal
 * manifest della build: non un elenco di root riscritto a mano nel test, che
 * resterebbe verde anche se qualcuno cancellasse la root dalla risorsa. Il
 * secondo conta quanto il primo: senza, un `path="."` che copre l'intera cache
 * passerebbe, e la root larga non la vedrebbe nessuno.
 *
 * Il caso «prima del fix» e' il primo test: con la sola root `enc_media/`
 * `getUriForFile` sul file in `drive_preview/` lancia e il test e' rosso.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FileProviderPathsTest {

    private val context: Context = RuntimeEnvironment.getApplication()

    /** La stessa authority che costruisce `DrivePreview.openExternally`. */
    private val autorita: String = "${context.packageName}.fileprovider"

    private fun fileInCache(percorso: String): File =
        File(context.cacheDir, percorso).apply {
            parentFile?.mkdirs()
            writeText("x")
        }

    /**
     * Azzera la cache STATICA delle strategy di `FileProvider`.
     *
     * AndroidX `FileProvider` tiene una `HashMap<String, PathStrategy>` statica
     * (`sCache`), e Robolectric assegna a OGNI metodo di test una `cacheDir`
     * DIVERSA. Senza azzerarla, il secondo test riuserebbe la strategy parsata dal
     * primo, che punta alla cache dell'altro test: il file non ricadrebbe in
     * nessuna root e il test fallirebbe (o passerebbe) per un motivo che non
     * c'entra niente con `file_paths.xml`. Verificato: e' esattamente il
     * fallimento osservato alla prima esecuzione. Si azzera per riflessione
     * perche' non esiste un'API pubblica; se il campo sparisse in una versione
     * futura, il test fallirebbe con `NoSuchFieldException`, cioe' in modo
     * rumoroso invece che silenzioso.
     */
    @Before
    fun azzeraLaCacheDelProvider() {
        val campo = FileProvider::class.java.getDeclaredField("sCache")
        campo.isAccessible = true
        (campo.get(null) as MutableMap<*, *>).clear()
    }

    @Test
    fun `la root copre il percorso scritto da DriveViewModel`() {
        val file = fileInCache("drive_preview/x.bin")

        val uri = FileProvider.getUriForFile(context, autorita, file)

        assertNotNull("getUriForFile ha restituito null", uri)
        assertTrue(
            "l'URI non contiene il segmento `drive_preview`: la root dichiarata " +
                "non e' quella che DriveViewModel usa. URI=$uri",
            uri.toString().contains("drive_preview/"),
        )
    }

    @Test
    fun `un percorso fuori da ogni root viene rifiutato`() {
        // Prova che i due test misurano davvero qualcosa: se una root larga
        // coprisse tutta la cache, questo percorso NON lancerebbe e il test
        // sarebbe rosso. E' la rete contro un `path="."` aggiunto per sbaglio.
        val fuori = fileInCache("altrove/x.bin")

        assertThrows(IllegalArgumentException::class.java) {
            FileProvider.getUriForFile(context, autorita, fuori)
        }
    }
}
