package io.github.NotWayOut.MIUINavBar.utils

import android.content.Context
import io.github.NotWayOut.MIUINavBar.R
import io.github.NotWayOut.MIUINavBar.config.ConfigSchema

/** Localize presentation only; preserve validation behavior and diagnostic exceptions. */
fun Context.userFacingError(error: Throwable?): String {
    val message = error?.localizedMessage ?: return getString(R.string.error_unknown)
    val resource = when (message) {
        "配置在恢复期间已更改，请重新选择备份" -> R.string.error_restore_conflict
        "已有文件操作正在进行" -> R.string.error_document_busy
        "文件操作已取消，请重新选择" -> R.string.error_document_cancelled
        "没有待重试的配置" -> R.string.error_no_pending
        "配置存储未确认写入成功，请重试" -> R.string.error_write_unconfirmed
        "框架未连接，设置未保存；请连接框架后重试" -> R.string.error_framework_disconnected
        "框架连接已变化，设置未保存；请重试" -> R.string.error_framework_changed
        "无法打开备份文档写入" -> R.string.error_backup_open_write
        "无法打开备份文档读取" -> R.string.error_backup_open_read
        "请选择 .json 配置文件" -> R.string.restore_invalid_file
        "备份超过 256 KiB 上限" -> R.string.error_backup_size
        "JSON 末尾存在多余内容" -> R.string.error_backup_trailing
        "不支持的备份格式或版本" -> R.string.error_backup_format
        "配置组不匹配" -> R.string.error_backup_group
        "备份含重复配置字段" -> R.string.error_backup_duplicate
        "未找到可识别的配置字段" -> R.string.error_backup_empty
        "备份必须是 JSON 对象或旧版数组" -> R.string.error_backup_root
        "完整快照缺少配置字段" -> R.string.error_backup_incomplete
        else -> null
    }
    if (resource != null) return getString(resource)
    for (key in ConfigSchema.backupKeys) {
        if (message == "$key 必须是布尔值") {
            return getString(R.string.error_backup_boolean, key)
        }
        val range = ConfigSchema.integers[key]?.range ?: continue
        if (message == "$key 必须是 $range 范围内的整数") {
            return getString(R.string.error_backup_integer, key, range.toString())
        }
    }
    // Provider, JSON parser and framework messages retain their original detail.
    return message
}
