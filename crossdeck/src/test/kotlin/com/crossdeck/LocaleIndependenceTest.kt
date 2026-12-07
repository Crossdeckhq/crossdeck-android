package com.crossdeck

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * Number formatting must not depend on the device locale. The frame-
 * jank rollup used `String.format("%.2f", x).toDouble()`, which throws
 * NumberFormatException on comma-decimal locales such as de_DE.
 */
class LocaleIndependenceTest {

    private lateinit var saved: Locale

    @Before
    fun saveLocale() {
        saved = Locale.getDefault()
    }

    @After
    fun restoreLocale() {
        Locale.setDefault(saved)
    }

    @Test
    fun `frame-jank percentage rounding works under a comma-decimal locale`() {
        for (locale in listOf(Locale.GERMANY, Locale.FRANCE, Locale.forLanguageTag("pt-BR"), Locale.US)) {
            Locale.setDefault(locale)
            assertEquals(12.5, roundToHundredths(12.5), 0.0)
            assertEquals(33.33, roundToHundredths(100.0 / 3.0), 0.0)
            assertEquals(66.67, roundToHundredths(200.0 / 3.0), 0.0)
            assertEquals(0.0, roundToHundredths(0.0), 0.0)
            assertEquals(100.0, roundToHundredths(100.0), 0.0)
        }
    }

    @Test
    fun `idempotency key hex is identical under any default locale`() {
        val expected = "a66b1640-efaf-bb4d-1261-6650033bf111"
        for (tag in listOf("de-DE", "ar-EG", "fa-IR", "hi-IN-u-nu-deva", "th-TH-u-nu-thai", "en-US")) {
            Locale.setDefault(Locale.forLanguageTag(tag))
            assertEquals(
                "locale $tag",
                expected,
                IdempotencyKey.deriveForPurchase(rail = "apple", signedTransactionInfo = "eyJ.jws.sig"),
            )
        }
    }
}
