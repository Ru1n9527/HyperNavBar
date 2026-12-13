package io.github.NotWayOut.MIUINavBar.config

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream

private const val INVALID_FORMAT = "不支持的备份格式或版本"
private const val DUPLICATE_FIELD = "备份含重复配置字段"

/** Versioned full snapshot; legacy MIUI Extra arrays deliberately merge only supplied keys. */
object BackupCodec {
    const val MAX_BYTES = 256 * 1024
    private const val FORMAT = "HyperNavBar.snapshot"

    fun encode(values: Map<String, *>): String = JSONObject()
        .put("format", FORMAT).put("version", 1)
        .put("name", PREFS_GROUP).put("content", JSONObject(ConfigSchema.normalize(values).filterKeys { it in ConfigSchema.backupKeys }))
        .toString()

    fun decode(text: String): Map<String, Any> {
        require(text.length <= MAX_BYTES && text.encodeToByteArray(throwOnInvalidSequence = true).size <= MAX_BYTES) {
            "备份超过 256 KiB 上限"
        }
        val root = StrictJsonParser(text).parse()
        val groups: List<*> = when (root) {
            is Map<*, *> -> {
                require(root["format"] == FORMAT && root["version"] == 1) { INVALID_FORMAT }
                require(root["name"] == PREFS_GROUP) { "配置组不匹配" }
                listOf(root)
            }
            is List<*> -> root
            else -> throw IllegalArgumentException("备份必须是 JSON 对象或旧版数组")
        }

        // Merge only recognized keys from matching groups. Check presence even for nulls,
        // then validate once so neither an earlier nor a later value can mask a bad field.
        val fields = linkedMapOf<String, Any?>()
        for (group in groups) {
            require(group is Map<*, *>) { INVALID_FORMAT }
            val name = group["name"]
            require(name is String && name.isNotBlank()) { "配置组不匹配" }
            val content = group["content"]
            require(content is Map<*, *>) { INVALID_FORMAT }
            if (name != PREFS_GROUP) continue
            for ((key, value) in content) {
                if (key !is String || key !in ConfigSchema.backupKeys) continue
                require(key !in fields) { DUPLICATE_FIELD }
                fields[key] = value
            }
        }
        return ConfigSchema.validateImport(fields, complete = root is Map<*, *>)
    }

    /** Bound actual streamed bytes, not untrusted provider metadata or decoded character count. */
    fun readBounded(input: InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val count = input.read(buffer, 0, minOf(buffer.size, MAX_BYTES + 1 - total))
            if (count < 0) break
            require(count > 0) { INVALID_FORMAT }
            total += count
            require(total <= MAX_BYTES) { "备份超过 256 KiB 上限" }
            output.write(buffer, 0, count)
        }
        return Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(output.toByteArray())).toString()
    }
}

/** Android's JSONTokener accepts non-JSON syntax and its JSONObject loses duplicate keys. */
private class StrictJsonParser(private val source: String) {
    private var offset = 0

    fun parse(): Any? {
        val result = value(0)
        whitespace()
        require(offset == source.length) { "JSON 末尾存在多余内容" }
        return result
    }

    private fun value(depth: Int): Any? {
        whitespace()
        val token = source.getOrNull(offset) ?: invalid()
        if (depth >= MAX_DEPTH && (token == '{' || token == '[')) invalid()
        return when (token) {
            '{' -> objectValue(depth + 1)
            '[' -> arrayValue(depth + 1)
            '"' -> stringValue()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", null)
            '-', in '0'..'9' -> numberValue()
            else -> invalid()
        }
    }

    private fun objectValue(depth: Int): Map<String, Any?> {
        offset++
        whitespace()
        val result = linkedMapOf<String, Any?>()
        if (take('}')) return result
        do {
            whitespace()
            val key = stringValue()
            require(key !in result) { DUPLICATE_FIELD }
            whitespace()
            if (!take(':')) invalid()
            result[key] = value(depth)
            whitespace()
        } while (take(','))
        if (!take('}')) invalid()
        return result
    }

    private fun arrayValue(depth: Int): List<Any?> {
        offset++
        whitespace()
        val result = mutableListOf<Any?>()
        if (take(']')) return result
        do {
            result.add(value(depth))
            whitespace()
        } while (take(','))
        if (!take(']')) invalid()
        return result
    }

    private fun stringValue(): String = buildString {
        if (!take('"')) invalid()
        while (!take('"')) {
            val c = stringChar()
            if (c.isLowSurrogate()) invalid()
            append(c)
            if (c.isHighSurrogate()) {
                val low = stringChar()
                if (!low.isLowSurrogate()) invalid()
                append(low)
            }
        }
    }

    private fun stringChar(): Char {
        val c = next()
        if (c < ' ') invalid()
        if (c != '\\') return c
        return when (val escaped = next()) {
            '"', '\\', '/' -> escaped
            'b' -> '\b'
            'f' -> '\u000c'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> {
                var code = 0
                repeat(4) {
                    val digit = next()
                    if (digit.code > 0x7f) invalid()
                    code = code * 16 + (digit.digitToIntOrNull(16) ?: invalid())
                }
                code.toChar()
            }
            else -> invalid()
        }
    }

    // Check the entire JSON number grammar, but only materialize integers that could fit
    // the schema. Unknown fields can contain arbitrarily large valid numbers within MAX_BYTES.
    private fun numberValue(): Any {
        val start = offset
        take('-')
        if (!take('0')) digits()
        var integer = true
        if (take('.')) {
            integer = false
            digits()
        }
        if (take('e') || take('E')) {
            integer = false
            if (!take('+')) take('-')
            digits()
        }
        if (!integer || offset - start > 11) return NonIntNumber
        return source.substring(start, offset).toIntOrNull() ?: NonIntNumber
    }

    private fun digits() {
        val start = offset
        while (offset < source.length && source[offset] in '0'..'9') offset++
        if (offset == start) invalid()
    }

    private fun literal(token: String, result: Boolean?): Boolean? {
        if (!source.startsWith(token, offset)) invalid()
        offset += token.length
        return result
    }

    private fun whitespace() {
        while (offset < source.length && source[offset] in " \t\r\n") offset++
    }

    private fun next(): Char = source.getOrNull(offset++) ?: invalid()

    private fun take(c: Char): Boolean {
        if (offset >= source.length || source[offset] != c) return false
        offset++
        return true
    }

    private fun invalid(): Nothing = throw IllegalArgumentException(INVALID_FORMAT)

    private object NonIntNumber

    private companion object {
        const val MAX_DEPTH = 64
    }
}
