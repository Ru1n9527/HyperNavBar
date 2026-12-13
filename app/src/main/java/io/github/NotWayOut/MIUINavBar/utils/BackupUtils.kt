package io.github.NotWayOut.MIUINavBar.utils

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import io.github.NotWayOut.MIUINavBar.config.ConfigDocument

/** Blocking provider operations. Only use a ticket created before launching the picker. */
object BackupUtils {
    fun backupFileName(): String = "HyperNavBar_configs_${System.currentTimeMillis()}.json"

    internal fun handleCreateDocument(context: Context, request: ConfigDocument, uri: Uri) {
        val bytes = request.export()
        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")) { "无法打开备份文档写入" }
            .use { it.write(bytes) }
    }

    internal fun handleReadDocument(context: Context, request: ConfigDocument, uri: Uri) {
        val displayName = context.contentResolver.query(
            uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
        )?.use { cursor ->
            val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
        }
        require(displayName == null || displayName.endsWith(".json", ignoreCase = true)) {
            "请选择 .json 配置文件"
        }
        request.restore(checkNotNull(context.contentResolver.openInputStream(uri)) { "无法打开备份文档读取" })
    }
}
