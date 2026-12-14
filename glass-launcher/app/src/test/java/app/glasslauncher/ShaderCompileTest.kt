package app.glasslauncher

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Every AGSL source must compile. Note: the host renderer ignores float
 * uniforms, so screenshots in tests show the fallback glass, never the shader.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ShaderCompileTest {
    private fun raw(id: Int): String {
        val res = ApplicationProvider.getApplicationContext<android.app.Application>().resources
        return res.openRawResource(id).bufferedReader().use { it.readText() }
    }

    private fun compile(name: String, src: String) {
        try {
            // The host renderer predates `child.eval(p)` (Android 13 AGSL) and
            // only knows `sample(child, p)`; everything else is checked as is.
            android.graphics.RuntimeShader(EVAL.replace(src) { "sample(${it.groupValues[1]}, " })
        } catch (t: Throwable) {
            val msg = t.message.orEmpty()
            val line = Regex("""error: (\d+):""").find(msg)?.groupValues?.get(1)?.toIntOrNull()
            val lines = src.lines()
            val context = if (line != null) {
                (maxOf(1, line - 2)..minOf(lines.size, line + 2)).joinToString("\n") { "$it: ${lines[it - 1]}" }
            } else {
                ""
            }
            fail("$name failed to compile:\n$msg\n$context")
        }
    }

    private val EVAL = Regex("""\b(\w+)\.eval\(""")

    @Test
    fun glass() = compile("glass", raw(R.raw.glass_common) + "\n" + raw(R.raw.glass))

    @Test
    fun lens() = compile("lens", raw(R.raw.glass_common) + "\n" + raw(R.raw.lens_fx))
}
