package com.example.data.local

import androidx.room.TypeConverter
import com.example.data.model.FolderSourceType
import com.example.data.model.SslMode

class Converters {
    @TypeConverter
    fun fromStringList(value: List<String>): String = value.joinToString(separator = "|")

    @TypeConverter
    fun toStringList(value: String): List<String> =
        if (value.isBlank()) emptyList() else value.split("|").map { it.trim() }.filter { it.isNotEmpty() }

    @TypeConverter
    fun fromFolderSourceType(value: FolderSourceType): String = value.name

    @TypeConverter
    fun toFolderSourceType(value: String): FolderSourceType =
        runCatching { FolderSourceType.valueOf(value) }.getOrDefault(FolderSourceType.SAF_TREE)

    @TypeConverter
    fun fromSslMode(value: SslMode): String = value.name

    @TypeConverter
    fun toSslMode(value: String): SslMode =
        runCatching { SslMode.valueOf(value) }.getOrDefault(SslMode.NONE)
}
