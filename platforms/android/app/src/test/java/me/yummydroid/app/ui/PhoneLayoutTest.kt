package me.yummydroid.app.ui

import android.content.res.Configuration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.data.AppSettings

class PhoneLayoutTest {
    @Test
    fun televisionHintIgnoresNightMode() {
        assertTrue(televisionUiMode(Configuration.UI_MODE_TYPE_TELEVISION or Configuration.UI_MODE_NIGHT_YES))
        assertFalse(televisionUiMode(Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES))
    }

    @Test
    fun orderingOnPhoneDoesNotMoveTheOtherLayoutOrASecondViewer() {
        val phone = AppSettings().detailsSectionOrder(42, phone = true)
        assertEquals(DetailsFocusBlock.Screenshots, phone.first())
        assertFalse(phone.any { it.name in setOf("Community", "Episodes", "Subscriptions") })
        assertEquals(defaultDetailsSectionOrder, phone)
        val settings = AppSettings().withDetailsSectionOrder(42, phone.reversed(), phone = true)
        assertEquals(phone.reversed(), settings.detailsSectionOrder(42, phone = true))
        assertEquals(defaultDetailsSectionOrder, settings.detailsSectionOrder(42, phone = false))
        assertEquals(phone, settings.detailsSectionOrder(43, phone = true))
        assertEquals(AppSettings(), settings.withDetailsSectionOrder(42, phone, phone = true))
    }

    @Test
    fun existingOrderSurvivesFirstEditOfTheOtherLayoutAndBothCanBeReset() {
        val previous = defaultDetailsSectionOrder.reversed()
        val oldNames = listOf("Community", "Episodes", "Subscriptions") + previous.map { it.name }
        val legacy = AppSettings(detailsSectionOrders = mapOf("guest" to oldNames))
        for (phone in listOf(false, true)) {
            assertEquals(previous, legacy.detailsSectionOrder(null, phone))
            val reset = legacy.withDetailsSectionOrder(null, defaultDetailsSectionOrder, phone)
            assertEquals(defaultDetailsSectionOrder, reset.detailsSectionOrder(null, phone))
            assertEquals(previous, reset.detailsSectionOrder(null, !phone))
            assertEquals(previous.map { it.name }, reset.detailsSectionOrders.values.single())
            assertEquals(AppSettings(), reset.withDetailsSectionOrder(null, defaultDetailsSectionOrder, !phone))
        }
    }
}
