package baduk.ogs

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LanguagesTest {

    /** The texts in a strings.xml file, by name, without those that stay the same. */
    private fun texts(folder: File): Map<String, String> =
        Regex("""<string name="(\w+)">(.*)</string>""").findAll(File(folder, "strings.xml").readText())
            .associate { it.groupValues[1] to it.groupValues[2] }

    private fun arguments(text: String) = Regex("""%\d\$[.\w]*[dfs]|%%""").findAll(text).map { it.value }.toList()

    @Test
    fun everyLanguageIsComplete() {
        val english = texts(File("src/main/res/values"))
        val folders = File("src/main/res").listFiles { file -> File(file, "strings.xml").exists() && file.name != "values" }!!
        assertEquals(setOf("de", "es", "fr", "it", "ja", "ko", "pt", "zh"), folders.map { it.name.removePrefix("values-") }.toSet())
        for (folder in folders) {
            val translated = texts(folder)
            assertEquals(folder.name, english.keys, translated.keys)
            for ((name, text) in english) {
                assertEquals("${folder.name} $name", arguments(text), arguments(translated.getValue(name)))
            }
        }
    }

    @Test
    fun countsTheGamesInEveryLanguage() {
        val expected = mapOf(
            "en" to listOf("Import 1 game", "Import 2 games"),
            "it" to listOf("Importa 1 partita", "Importa 2 partite"),
            "de" to listOf("1 Partie importieren", "2 Partien importieren"),
            "fr" to listOf("Importer 1 partie", "Importer 2 parties"),
            "es" to listOf("Importar 1 partida", "Importar 2 partidas"),
            "pt" to listOf("Importar 1 partida", "Importar 2 partidas"),
            "ja" to listOf("1局を取り込む", "2局を取り込む"),
            "zh" to listOf("导入1局", "导入2局"),
            "ko" to listOf("1국 가져오기", "2국 가져오기"),
        )
        for ((language, texts) in expected) {
            RuntimeEnvironment.setQualifiers(language)
            val resources = ApplicationProvider.getApplicationContext<Application>().resources
            assertEquals(texts, listOf(1, 2).map { resources.getQuantityString(R.plurals.import_games, it, it) })
        }
    }
}
