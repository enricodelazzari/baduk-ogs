package baduk.ogs

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ResultTest {

    private fun result(outcome: String, isWon: Boolean?) =
        ApplicationProvider.getApplicationContext<Application>().resources.result(Game(1, "Rival", true, 19, 0, outcome, isWon))

    @Test
    fun saysHowTheGameWent() {
        assertEquals("Won by resignation", result("Resignation", true))
        assertEquals("Lost by resignation", result("Resignation", false))
        assertEquals("Won on time", result("Timeout", true))
        assertEquals("Lost by 6.5 points", result("6.5 points", false))
        assertEquals("Won by 12 points", result("12 points", true))
        assertEquals("Won by 1 point", result("1 point", true))
        assertEquals("Draw", result("0 points", null))
        assertEquals("Canceled", result("Cancellation", null))
    }

    @Test
    fun showsUnusualOutcomesAsTheyAre() {
        assertEquals("Won (Moderator Decision)", result("Moderator Decision", true))
        assertEquals("Moderator Decision", result("Moderator Decision", null))
        assertEquals("Lost", result("", false))
        assertEquals("No result", result("", null))
    }

    @Test
    @Config(qualifiers = "it")
    fun writesTheNumbersAsInTheLanguage() {
        assertEquals("Persa di 6,5 punti", result("6.5 points", false))
    }
}
