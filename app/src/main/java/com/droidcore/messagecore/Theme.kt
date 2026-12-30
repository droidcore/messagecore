package com.droidcore.messagecore

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val Light = lightColorScheme(primary = Color(0xFF176C3E), onPrimary = Color.White, primaryContainer = Color(0xFFB0F1C3), onPrimaryContainer = Color(0xFF00210F), secondaryContainer = Color(0xFFD2E8D5), onSecondaryContainer = Color(0xFF0D1F13),
    tertiaryContainer = Color(0xFFBEEAF7), onTertiaryContainer = Color(0xFF001F26), background = Color(0xFFF6FBF3), surface = Color(0xFFF6FBF3), surfaceBright = Color(0xFFF6FBF3), surfaceDim = Color(0xFFD6DBD4), surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF0F5ED), surfaceContainer = Color(0xFFEAEFE8),
    secondary = Color(0xFF4F6354), tertiary = Color(0xFF3A6470), onSurface = Color(0xFF181D19), onBackground = Color(0xFF181D19), onSurfaceVariant = Color(0xFF414942), surfaceVariant = Color(0xFFDDE5DB), outline = Color(0xFF717971), outlineVariant = Color(0xFFC1C9BF), surfaceContainerHigh = Color(0xFFE4EAE2), surfaceContainerHighest = Color(0xFFDFE4DC))
private val Dark = darkColorScheme(primary = Color(0xFF86DFA4), onPrimary = Color(0xFF00391B), primaryContainer = Color(0xFF0B522C), onPrimaryContainer = Color(0xFFB0F1C3), secondaryContainer = Color(0xFF384B3D), onSecondaryContainer = Color(0xFFD2E8D5),
    tertiaryContainer = Color(0xFF1F4D58), onTertiaryContainer = Color(0xFFBEEAF7), background = Color(0xFF101411), surface = Color(0xFF101411), surfaceBright = Color(0xFF353B36), surfaceDim = Color(0xFF101411), surfaceContainerLowest = Color(0xFF0A0F0B), surfaceContainerLow = Color(0xFF181D19), surfaceContainer = Color(0xFF1C211D),
    secondary = Color(0xFFB6CCB9), tertiary = Color(0xFFA2CEDB), onSurface = Color(0xFFDFE4DC), onBackground = Color(0xFFDFE4DC), onSurfaceVariant = Color(0xFFC1C9BF), surfaceVariant = Color(0xFF414942), outline = Color(0xFF8B938A), outlineVariant = Color(0xFF414942), surfaceContainerHigh = Color(0xFF262B27), surfaceContainerHighest = Color(0xFF313631))

@Composable
fun MessagesTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val c = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(c) else dynamicLightColorScheme(c)
        dark -> Dark
        else -> Light
    }
    MaterialExpressiveTheme(colorScheme = colors, motionScheme = MotionScheme.expressive(), content = content)
}

/** Decodes off the main thread and no larger than needed. */
@Composable
fun Photo(uri: Uri, side: Int, modifier: Modifier = Modifier, description: String? = null, scale: ContentScale = ContentScale.Crop) {
    val c = LocalContext.current
    val image by produceState<Bitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            try {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, uri)) { decoder, info, _ ->
                    val f = minOf(1f, side.toFloat() / maxOf(info.size.width, info.size.height))
                    decoder.setTargetSize(maxOf(1, (info.size.width * f).toInt()), maxOf(1, (info.size.height * f).toInt()))
                }
            } catch (_: Exception) { null }
        }
    }
    image?.let { Image(it.asImageBitmap(), description, modifier, contentScale = scale) } ?: Box(modifier)
}

/** One expressive shape per person, always the same one. */
@Composable
fun Avatar(people: List<Contact>, size: Dp = 48.dp) {
    val seed = people.sumOf { it.title.hashCode() }
    val shape = listOf(MaterialShapes.Cookie9Sided, MaterialShapes.Cookie4Sided, MaterialShapes.Clover4Leaf, MaterialShapes.Sunny, MaterialShapes.Circle, MaterialShapes.Cookie6Sided)[Math.floorMod(seed, 6)].toShape()
    val scheme = MaterialTheme.colorScheme
    val (fill, ink) = listOf(scheme.primaryContainer to scheme.onPrimaryContainer, scheme.secondaryContainer to scheme.onSecondaryContainer, scheme.tertiaryContainer to scheme.onTertiaryContainer)[Math.floorMod(seed / 7, 3)]
    Box(Modifier.size(size).clip(shape).background(fill).clearAndSetSemantics {}, Alignment.Center) {
        val photo = people.singleOrNull()?.photo
        val letter = people.firstOrNull()?.name?.firstOrNull { it.isLetter() }
        if (photo != null) Photo(photo, 192, Modifier.fillMaxSize())
        else if (letter != null) Text(letter.uppercase(), color = ink, style = MaterialTheme.typography.titleMediumEmphasized)
        else Icon(painterResource(R.drawable.ic_person), null, tint = ink)
    }
}
