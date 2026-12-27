package app.cratehop.ui

import androidx.annotation.DrawableRes
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource

/** Material Symbols, rounded (Google, Apache License 2.0): res/drawable/s_*.xml. said null = decoration. */
@Composable internal fun Sym(@DrawableRes id: Int, said: String?, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) = Icon(painterResource(id), said, modifier, tint)
