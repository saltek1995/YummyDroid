package me.yummydroid.app.ui

import androidx.activity.ComponentDialog
import org.robolectric.shadows.ShadowDialog

internal fun frontDialog() = ShadowDialog.getShownDialogs().filterIsInstance<ComponentDialog>().last { it.isShowing }

internal fun pressDialogBack() = frontDialog().also { it.onBackPressedDispatcher.onBackPressed() }
