package baduk.ogs

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException

const val SGF_TYPE = "application/x-go-sgf"

/** Lets Baduk read the files it receives, and only those. */
class SgfProvider : FileProvider() {
    override fun getType(uri: Uri): String = SGF_TYPE
}

/** The games downloaded for Baduk. They stay until the next time, because Baduk reads them later. */
class SgfFiles(private val context: Context) {

    private val folder = File(context.cacheDir, "games")

    fun clear() {
        folder.deleteRecursively()
    }

    fun has(gameId: Long): Boolean = file(gameId).exists()

    /** The file appears only once it is complete. */
    fun save(gameId: Long, sgf: ByteArray) {
        folder.mkdirs()
        val partial = File(folder, "$gameId.part")
        partial.writeBytes(sgf)
        if (!partial.renameTo(file(gameId))) throw IOException("Cannot write ${file(gameId).name}")
    }

    /** What Baduk receives: the files of [games], which are pairs of a number and when that game ended. */
    fun answer(games: List<Pair<Long, Long>>): Intent {
        val items = games.map { (id, _) ->
            ClipData.Item(FileProvider.getUriForFile(context, "${context.packageName}.files", file(id)))
        }
        val clip = ClipData("OGS", arrayOf(SGF_TYPE), items.first())
        items.drop(1).forEach(clip::addItem)
        return Intent().apply {
            type = SGF_TYPE
            clipData = clip
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            putExtra("endedAt", games.map { (_, endedAt) -> endedAt }.toLongArray())
        }
    }

    private fun file(gameId: Long) = File(folder, "$gameId.sgf")
}
