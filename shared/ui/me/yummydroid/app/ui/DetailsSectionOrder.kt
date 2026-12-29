package me.yummydroid.app.ui

import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.normalizeSectionOrder

private val sectionsByName = defaultDetailsSectionOrder.associateBy { it.name }

private fun detailsOrderKey(viewer: Long?, phone: Boolean) =
    sectionOrderViewerKey(viewer) + if (phone) ":phone" else ":wide"

internal fun AppSettings.detailsSectionOrder(viewer: Long?, phone: Boolean = false): List<DetailsFocusBlock> {
    val names = detailsSectionOrders[detailsOrderKey(viewer, phone)]
        ?: detailsSectionOrders[sectionOrderViewerKey(viewer)] ?: return defaultDetailsSectionOrder
    // Older layouts listed Episodes, Community and Subscriptions. Those now open from the header.
    return (names.mapNotNull(sectionsByName::get) + defaultDetailsSectionOrder).distinct()
}

internal fun AppSettings.withDetailsSectionOrder(
    viewer: Long?, order: List<DetailsFocusBlock>, phone: Boolean = false,
): AppSettings {
    val orders = detailsSectionOrders.toMutableMap()
    // Keep an existing preference on both screens until the user edits one.
    orders.remove(sectionOrderViewerKey(viewer))?.let { legacy ->
        orders.putIfAbsent(detailsOrderKey(viewer, !phone), legacy.filter { it in sectionsByName }.distinct())
    }
    val key = detailsOrderKey(viewer, phone)
    val normalized = normalizeSectionOrder(order, defaultDetailsSectionOrder)
    if (normalized == defaultDetailsSectionOrder) orders.remove(key)
    else orders[key] = normalized.map { it.name }
    return copy(detailsSectionOrders = orders)
}
