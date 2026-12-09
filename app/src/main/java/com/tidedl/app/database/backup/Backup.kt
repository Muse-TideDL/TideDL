package com.tidedl.app.database.backup

import com.tidedl.app.database.objects.CommandTemplate
import com.tidedl.app.database.objects.DownloadedVideoInfo
import com.tidedl.app.database.objects.OptionShortcut
import kotlinx.serialization.Serializable

@Serializable
data class Backup(
    val templates: List<CommandTemplate>? = null,
    val shortcuts: List<OptionShortcut>? = null,
    val downloadHistory: List<DownloadedVideoInfo>? = null,
)
