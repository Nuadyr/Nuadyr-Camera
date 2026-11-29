package io.github.nuadyr.theme

import android.content.Context
import android.util.TypedValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.reflect.Modifier

/** Checks the XML resources: naming (no collisions downstream) and the light / dark values. */
@RunWith(RobolectricTestRunner::class)
class NuadyrResourcesTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    private fun resourceNames(type: Class<*>): List<String> =
        type.fields.filter { Modifier.isStatic(it.modifiers) }.map { it.name }

    // ---- naming ---------------------------------------------------------------------------

    @Test
    fun colorResources_areAllPrefixed() {
        val names = resourceNames(R.color::class.java)

        assertTrue("expected the library's colours in R.color", names.isNotEmpty())
        val unprefixed = names.filterNot { it.startsWith("nuadyr_") }
        assertTrue("colours without the nuadyr_ prefix: $unprefixed", unprefixed.isEmpty())
    }

    @Test
    fun styleResources_areOnlyTheNuadyrTheme() {
        // Style names cannot be snake_case prefixed without breaking `@style/Theme.Nuadyr`, the public name.
        assertEquals(listOf("Theme_Nuadyr"), resourceNames(R.style::class.java))
    }

    // ---- values ---------------------------------------------------------------------------

    @Test
    @Config(qualifiers = "notnight")
    fun windowBackgroundColor_light() {
        assertEquals(0xFFF5F6F7.toInt(), context.getColor(R.color.nuadyr_window_background))
    }

    @Test
    @Config(qualifiers = "night")
    fun windowBackgroundColor_dark() {
        assertEquals(0xFF111213.toInt(), context.getColor(R.color.nuadyr_window_background))
    }

    @Test
    fun launcherBackgroundColor_light() {
        assertEquals(0xFF1A1A1D.toInt(), context.getColor(R.color.nuadyr_ic_launcher_background))
    }

    @Test
    @Config(qualifiers = "night")
    fun launcherBackgroundColor_isNotOverriddenInDark() {
        assertEquals(0xFF1A1A1D.toInt(), context.getColor(R.color.nuadyr_ic_launcher_background))
    }

    // ---- Theme.Nuadyr ---------------------------------------------------------------------

    private fun resolve(attr: Int): TypedValue {
        val theme = context.resources.newTheme()
        theme.applyStyle(R.style.Theme_Nuadyr, true)
        val value = TypedValue()
        assertTrue("attribute $attr is not set by Theme.Nuadyr", theme.resolveAttribute(attr, value, true))
        return value
    }

    @Test
    @Config(qualifiers = "notnight")
    fun nuadyrTheme_light_setsWindowBackgroundAndTransparentBars() {
        assertEquals(0xFFF5F6F7.toInt(), resolve(android.R.attr.windowBackground).data)
        assertEquals(0, resolve(android.R.attr.statusBarColor).data)
        assertEquals(0, resolve(android.R.attr.navigationBarColor).data)
    }

    @Test
    @Config(qualifiers = "night")
    fun nuadyrTheme_dark_setsWindowBackgroundAndTransparentBars() {
        assertEquals(0xFF111213.toInt(), resolve(android.R.attr.windowBackground).data)
        assertEquals(0, resolve(android.R.attr.statusBarColor).data)
        assertEquals(0, resolve(android.R.attr.navigationBarColor).data)
    }
}
