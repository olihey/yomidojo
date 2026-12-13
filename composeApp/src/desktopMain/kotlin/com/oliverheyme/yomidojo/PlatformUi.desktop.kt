package com.oliverheyme.yomidojo

import androidx.compose.runtime.Composable

// Desktop windows have no system bars to hide, and macOS doesn't sleep the display while the
// app is reading in the foreground often enough to matter yet (PLAN.md §12a).
@Composable
actual fun ImmersiveMode(enabled: Boolean) {}

@Composable
actual fun KeepScreenOn(enabled: Boolean) {}
