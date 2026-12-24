package baduk.ogs

import android.app.Application
import android.graphics.Paint
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class FontTest {

    /** Or the text would not be in the middle of the buttons. */
    @Test
    fun capitalsAreInTheMiddleOfTheLine() {
        val resources = ApplicationProvider.getApplicationContext<Application>().resources
        for (font in listOf(R.font.zen_kaku_medium, R.font.zen_kaku_bold, R.font.zen_kaku_black)) {
            val paint = Paint().apply {
                typeface = resources.getFont(font)
                textSize = 1000f
            }
            val capital = Rect().also { paint.getTextBounds("H", 0, 1, it) }
            val line = paint.fontMetrics
            assertEquals((line.ascent + line.descent) / 2, capital.exactCenterY(), 10f)
        }
    }
}
