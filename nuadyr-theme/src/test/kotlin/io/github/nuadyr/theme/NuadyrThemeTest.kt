package io.github.nuadyr.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Renders [NuadyrTheme] on the JVM with Robolectric and reads back what a screen would see.
 * No device or emulator is needed. `night` / `notnight` qualifiers drive isSystemInDarkTheme().
 */
@RunWith(RobolectricTestRunner::class)
class NuadyrThemeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class Rendered(
        val scheme: ColorScheme,
        val typography: Typography,
        val extras: NuadyrColors,
    )

    private fun renderTheme(): Rendered {
        var rendered: Rendered? = null
        composeRule.setContent {
            NuadyrTheme {
                rendered = Rendered(
                    scheme = MaterialTheme.colorScheme,
                    typography = MaterialTheme.typography,
                    extras = LocalNuadyrColors.current,
                )
            }
        }
        composeRule.waitForIdle()
        return checkNotNull(rendered) { "NuadyrTheme never composed its content" }
    }

    private fun assertTokens(expected: List<Pair<String, Color>>, actual: List<Pair<String, Color>>) {
        assertEquals(expected.map { it.first }, actual.map { it.first })
        expected.zip(actual).forEach { (want, got) ->
            assertEquals("token ${want.first}", want.second, got.second)
        }
    }

    private fun ColorScheme.tokens() = listOf(
        "primary" to primary,
        "onPrimary" to onPrimary,
        "primaryContainer" to primaryContainer,
        "onPrimaryContainer" to onPrimaryContainer,
        "secondary" to secondary,
        "onSecondary" to onSecondary,
        "background" to background,
        "onBackground" to onBackground,
        "surface" to surface,
        "onSurface" to onSurface,
        "surfaceVariant" to surfaceVariant,
        "onSurfaceVariant" to onSurfaceVariant,
        "outline" to outline,
        "outlineVariant" to outlineVariant,
        "error" to error,
        "onError" to onError,
        "errorContainer" to errorContainer,
        "onErrorContainer" to onErrorContainer,
    )

    private fun NuadyrColors.tokens() = listOf(
        "route" to route,
        "pin" to pin,
        "brand" to brand,
        "onBrand" to onBrand,
        "onBrandSoft" to onBrandSoft,
        "inkSoft" to inkSoft,
        "heading" to heading,
    )

    // ---- colour schemes -------------------------------------------------------------------

    @Test
    @Config(qualifiers = "notnight")
    fun lightMode_usesLightColorScheme() {
        assertTokens(
            expected = listOf(
                "primary" to Color(0xFF223D55),
                "onPrimary" to Color.White,
                "primaryContainer" to Color(0xFFCFCFE7),
                "onPrimaryContainer" to Color(0xFF193142),
                "secondary" to Color(0xFF43444B),
                "onSecondary" to Color.White,
                "background" to Color(0xFFF5F6F7),
                "onBackground" to Color(0xFF111213),
                "surface" to Color.White,
                "onSurface" to Color(0xFF111213),
                "surfaceVariant" to Color(0xFFE9EAEC),
                "onSurfaceVariant" to Color(0xFF43444B),
                "outline" to Color(0xFF656672),
                "outlineVariant" to Color(0xFFD1D3D7),
                "error" to Color(0xFFC0262D),
                "onError" to Color.White,
                "errorContainer" to Color(0xFFFBE4E7),
                "onErrorContainer" to Color(0xFF7A0F1F),
            ),
            actual = renderTheme().scheme.tokens(),
        )
    }

    @Test
    @Config(qualifiers = "night")
    fun darkMode_usesDarkColorScheme() {
        assertTokens(
            expected = listOf(
                "primary" to Color(0xFFBBBBDD),
                "onPrimary" to Color(0xFF111213),
                "primaryContainer" to Color(0xFF193142),
                "onPrimaryContainer" to Color(0xFFCFCFE7),
                "secondary" to Color(0xFFBEBBB2),
                "onSecondary" to Color(0xFF111213),
                "background" to Color(0xFF111213),
                "onBackground" to Color(0xFFCDCAC1),
                "surface" to Color(0xFF1A1A1D),
                "onSurface" to Color(0xFFCDCAC1),
                "surfaceVariant" to Color(0xFF2C2C30),
                "onSurfaceVariant" to Color(0xFFBEBBB2),
                "outline" to Color(0xFF888A96),
                "outlineVariant" to Color(0xFF43444B),
                "error" to Color(0xFFFF3333),
                "onError" to Color(0xFF111213),
                "errorContainer" to Color(0xFF330000),
                "onErrorContainer" to Color(0xFFFF6666),
            ),
            actual = renderTheme().scheme.tokens(),
        )
    }

    @Test
    @Config(qualifiers = "notnight")
    fun lightMode_providesLightExtraColors() {
        assertTokens(
            expected = listOf(
                "route" to Color(0xFF4A61A6),
                "pin" to Color(0xFFB3261E),
                "brand" to Color(0xFF1A1A1D),
                "onBrand" to Color(0xFFF5F6F7),
                "onBrandSoft" to Color(0xFFD1D3D7),
                "inkSoft" to Color(0xFF43444B),
                "heading" to Color(0xFF111213),
            ),
            actual = renderTheme().extras.tokens(),
        )
    }

    @Test
    @Config(qualifiers = "night")
    fun darkMode_providesDarkExtraColors() {
        assertTokens(
            expected = listOf(
                "route" to Color(0xFF8E90C7),
                "pin" to Color(0xFFFF8A80),
                "brand" to Color(0xFF1A1A1D),
                "onBrand" to Color(0xFFF5F6F7),
                "onBrandSoft" to Color(0xFFD1D3D7),
                "inkSoft" to Color(0xFFBEBBB2),
                "heading" to Color(0xFFE6E3DA),
            ),
            actual = renderTheme().extras.tokens(),
        )
    }

    @Test
    fun extraColors_withoutTheme_fallBackToLight() {
        var extras: NuadyrColors? = null
        composeRule.setContent { extras = LocalNuadyrColors.current }
        composeRule.waitForIdle()

        assertEquals(Color(0xFF4A61A6), checkNotNull(extras).route)
        assertEquals(Color(0xFF111213), checkNotNull(extras).heading)
    }

    // ---- typography -----------------------------------------------------------------------

    @Test
    @Config(qualifiers = "notnight")
    fun typography_lightMode_usesSerifTitlesAndMaterialDefaultsElsewhere() = assertNuadyrTypography()

    @Test
    @Config(qualifiers = "night")
    fun typography_darkMode_matchesLightMode() = assertNuadyrTypography()

    private fun assertNuadyrTypography() {
        val base = Typography()
        val typography = renderTheme().typography

        // The three title styles switch to a semi-bold serif and keep everything else from Material 3.
        fun serif(style: TextStyle) = style.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold)
        assertEquals(serif(base.titleLarge), typography.titleLarge)
        assertEquals(serif(base.titleMedium), typography.titleMedium)
        assertEquals(serif(base.titleSmall), typography.titleSmall)
        assertEquals(FontFamily.Serif, typography.titleLarge.fontFamily)
        assertEquals(FontWeight.SemiBold, typography.titleLarge.fontWeight)

        // Every other style is untouched Material 3.
        assertEquals(base.displayLarge, typography.displayLarge)
        assertEquals(base.displayMedium, typography.displayMedium)
        assertEquals(base.displaySmall, typography.displaySmall)
        assertEquals(base.headlineLarge, typography.headlineLarge)
        assertEquals(base.headlineMedium, typography.headlineMedium)
        assertEquals(base.headlineSmall, typography.headlineSmall)
        assertEquals(base.bodyLarge, typography.bodyLarge)
        assertEquals(base.bodyMedium, typography.bodyMedium)
        assertEquals(base.bodySmall, typography.bodySmall)
        assertEquals(base.labelLarge, typography.labelLarge)
        assertEquals(base.labelMedium, typography.labelMedium)
        assertEquals(base.labelSmall, typography.labelSmall)
    }

    // ---- theme application ----------------------------------------------------------------

    @Test
    fun content_isRenderedInsideTheTheme() {
        composeRule.setContent {
            NuadyrTheme { Text("Hello Nuadyr") }
        }

        composeRule.onNodeWithText("Hello Nuadyr").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "notnight")
    fun materialTheme_insideNuadyrTheme_readsNuadyrColors() {
        var primary: Color? = null
        composeRule.setContent {
            NuadyrTheme { primary = MaterialTheme.colorScheme.primary }
        }
        composeRule.waitForIdle()

        assertEquals(Color(0xFF223D55), primary)
    }
}
