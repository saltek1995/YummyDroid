package me.yummydroid.app.ui

import me.yummydroid.app.R
import me.yummydroid.app.data.NotificationCategory

internal val NotificationCategory.label
    get() = when (this) {
        NotificationCategory.Episodes -> R.string.notification_filter_episodes
        NotificationCategory.Comments -> R.string.notification_filter_comments
        NotificationCategory.Messages -> R.string.notification_filter_messages
        NotificationCategory.News -> R.string.notification_filter_news
        NotificationCategory.Other -> R.string.notification_filter_other
    }
