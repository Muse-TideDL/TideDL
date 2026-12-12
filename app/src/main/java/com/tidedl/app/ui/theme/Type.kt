@file:OptIn(ExperimentalTextApi::class, ExperimentalTextApi::class, ExperimentalTextApi::class)

package com.tidedl.app.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextDirection

val Typography =
    Typography().run {
        copy(
            bodyLarge = bodyLarge.applyLinebreak().applyTextDirection(),
            bodyMedium = bodyMedium.applyLinebreak().applyTextDirection(),
            bodySmall = bodySmall.applyLinebreak().applyTextDirection()
                .copy(lineHeight = 18.sp),
            titleLarge = titleLarge.applyTextDirection()
                .copy(fontWeight = FontWeight.SemiBold),
            titleMedium = titleMedium.applyTextDirection()
                .copy(fontWeight = FontWeight.SemiBold),
            titleSmall = titleSmall.applyTextDirection()
                .copy(fontWeight = FontWeight.Medium),
            headlineSmall = headlineSmall.applyTextDirection()
                .copy(fontWeight = FontWeight.SemiBold),
            headlineMedium = headlineMedium.applyTextDirection()
                .copy(fontWeight = FontWeight.SemiBold),
            headlineLarge = headlineLarge.applyTextDirection()
                .copy(fontWeight = FontWeight.SemiBold),
            displaySmall = displaySmall.applyTextDirection(),
            displayMedium = displayMedium.applyTextDirection(),
            displayLarge = displayLarge.applyTextDirection(),
            labelLarge = labelLarge.applyTextDirection(),
            labelMedium = labelMedium.applyTextDirection(),
            labelSmall = labelSmall.applyTextDirection(),
        )
    }

private fun TextStyle.applyLinebreak(): TextStyle = this.copy(lineBreak = LineBreak.Paragraph)

private fun TextStyle.applyTextDirection(): TextStyle =
    this.copy(textDirection = TextDirection.Content)
