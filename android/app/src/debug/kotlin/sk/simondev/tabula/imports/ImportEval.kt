package sk.simondev.tabula.imports

import android.graphics.ImageDecoder
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import sk.simondev.tabula.core.support.JSONValue
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.core.support.jsonObject
import sk.simondev.tabula.design.Text
import sk.simondev.tabula.sharing.QRScanning
import java.io.File

/**
 * Runs the real pipeline over `files/import-eval/<name>.jpg` in the app's private folder and writes `<name>.json` (what `ImportImageEvalTests` scores)
 * and `<name>.raw.json` (what the recogniser returned). See `android/tools/import-eval.sh`.
 */
@Composable
internal fun ImportEval() {
    val context = LocalContext.current
    var status by remember { mutableStateOf("running") }
    LaunchedEffect(Unit) {
        val directory = File(context.filesDir, "import-eval")
        val times = StringBuilder()
        for (file in directory.listFiles { file -> file.extension == "jpg" }.orEmpty().sorted()) {
            val image = ImportImageLoader.decode { ImageDecoder.createSource(file) } ?: continue
            // "sk-…" or "blind-ro-…": the picture's language stands for the app's, as in `ImportImageEvalTests`; "auto-…" for an English app.
            val language = file.name.split('-').firstOrNull { it.length == 2 }
            val start = System.nanoTime()
            val table = TableReader.read(image, language)
            times.append("${file.nameWithoutExtension} ${image.width}x${image.height} ${(System.nanoTime() - start) / 1_000_000}\n")
            File(directory, "${file.nameWithoutExtension}.json").writeBytes(TabulaJSON.encode(table))
            val raw = TableReader.readings(image, TableReader.script(language)).map { (area, reading) -> jsonObject("area" to area, "reading" to reading) }
            File(directory, "${file.nameWithoutExtension}.raw.json").writeBytes(TabulaJSON.encode(JSONValue.Array(raw)))
            status = file.name
        }
        // Pictures of QR codes: the texts the share import reads in them.
        for (file in directory.listFiles { file -> file.extension == "png" }.orEmpty()) {
            val image = ImportImageLoader.decode { ImageDecoder.createSource(file) } ?: continue
            File(directory, "${file.nameWithoutExtension}.qr.json").writeBytes(TabulaJSON.encode(JSONValue.Array(QRScanning.payloads(image).map(JSONValue::Text))))
        }
        File(directory, "done.txt").writeText(times.toString())
        status = "done"
    }
    Text(status)
}
