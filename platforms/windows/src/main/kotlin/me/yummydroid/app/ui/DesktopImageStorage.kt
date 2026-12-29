package me.yummydroid.app.ui

internal suspend fun desktopImageCacheBytes(): Long = desktopImageMemoryBytes() + desktopImageDiskBytes()

internal suspend fun clearDesktopImageCache() {
    clearDesktopImageMemory()
    clearDesktopImageDisk()
}
