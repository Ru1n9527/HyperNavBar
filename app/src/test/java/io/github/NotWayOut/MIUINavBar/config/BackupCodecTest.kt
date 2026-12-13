package io.github.NotWayOut.MIUINavBar.config

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream

class BackupCodecTest {
    @Test fun nonProgressingProviderCannotSpinForever() {
        val input = object : java.io.InputStream() {
            var calls = 0
            override fun read(): Int = error("unexpected byte read")
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                check(++calls == 1) { "repeated an empty provider read" }
                return 0
            }
        }
        assertThrows(IllegalArgumentException::class.java) { BackupCodec.readBounded(input) }
    }

    private fun legacy(content: String) = """[{"name":"chen_main_settings","content":$content}]"""
    private fun withExtra(value: String) = legacy("""{"$KEY_HOME_HANDLE_ANIM":true,"extra":$value}""")
    private fun snapshot(content: String, version: String = "1") =
        """{"format":"HyperNavBar.snapshot","version":$version,"name":"$PREFS_GROUP","content":$content}"""

    private fun fullContent() = JSONObject(BackupCodec.encode(emptyMap<String, Any>())).getJSONObject("content")

    private fun rejected(text: String) = assertThrows(text.take(160), IllegalArgumentException::class.java) {
        BackupCodec.decode(text)
    }

    private fun duplicate(text: String) {
        assertEquals("备份含重复配置字段", rejected(text).message)
    }

    @Test fun emptyPreferencesExportACompleteRoundTrippableSnapshot() {
        val defaults = ConfigSchema.normalize(emptyMap<String, Any>()).filterKeys { it in ConfigSchema.backupKeys }
        assertEquals(defaults, BackupCodec.decode(BackupCodec.encode(emptyMap<String, Any>())))
        val customized = defaults.toMutableMap().apply {
            put(KEY_HIDE_LAUNCHER_ICON, true)
            put("home_handle_setting_offsety_home", -15)
        }
        assertEquals(customized.filterKeys { it in ConfigSchema.backupKeys }, BackupCodec.decode(BackupCodec.encode(customized)))
    }

    @Test fun launcherIconNeverMigratesFromEitherFormat() {
        val encoded = JSONObject(BackupCodec.encode(mapOf(KEY_HIDE_LAUNCHER_ICON to true)))
        assertFalse(encoded.getJSONObject("content").has(KEY_HIDE_LAUNCHER_ICON))
        encoded.getJSONObject("content").put(KEY_HIDE_LAUNCHER_ICON, true)
        assertFalse(BackupCodec.decode(encoded.toString()).containsKey(KEY_HIDE_LAUNCHER_ICON))
        assertEquals(mapOf(KEY_HOME_HANDLE_ANIM to true), BackupCodec.decode(legacy(
            """{"chen_home_handle_anim":true,"hide_launcher_icon":true}"""
        )))
    }

    @Test fun sparseLegacyBackupDoesNotResetMissingSettings() {
        val patch = BackupCodec.decode(legacy("""{"chen_home_handle_anim":true,"unrelated":"ignored"}"""))
        assertEquals(mapOf(KEY_HOME_HANDLE_ANIM to true), patch)
        val existing = ConfigSchema.normalize(emptyMap<String, Any>()).toMutableMap()
        existing[KEY_HOME_HANDLE_BLUR_EFFECT] = true
        existing.putAll(patch)
        assertEquals(true, existing[KEY_HOME_HANDLE_BLUR_EFFECT])
    }

    @Test fun rejectsAllInvalidRecognizedFieldsBeforeCallerCanApply() {
        val existing = mutableMapOf<String, Any>(KEY_HOME_HANDLE_ANIM to false)
        for (invalid in listOf("null", "\"5\"", "5.0", "3001", "-1", "true", "2147483648")) {
            assertThrows(IllegalArgumentException::class.java) {
                existing.putAll(BackupCodec.decode(legacy(
                    """{"chen_home_handle_anim":true,"home_handle_setting_duration_xy_home":$invalid}"""
                )))
            }
            assertEquals(mapOf(KEY_HOME_HANDLE_ANIM to false), existing)
        }
    }

    @Test fun rejectsIncompleteSnapshotsUnknownVersionsDuplicatesAndTrailingGarbage() {
        val json = JSONObject(BackupCodec.encode(emptyMap<String, Any>()))
        json.getJSONObject("content").remove(KEY_HOME_HANDLE_ANIM)
        assertThrows(IllegalArgumentException::class.java) { BackupCodec.decode(json.toString()) }
        json.put("version", 2)
        assertThrows(IllegalArgumentException::class.java) { BackupCodec.decode(json.toString()) }
        val group = """{"name":"chen_main_settings","content":{"chen_home_handle_anim":true}}"""
        assertThrows(IllegalArgumentException::class.java) { BackupCodec.decode("[$group,$group]") }
        assertThrows(IllegalArgumentException::class.java) { BackupCodec.decode("[$group] trailing") }
        assertThrows(IllegalArgumentException::class.java) { BackupCodec.decode("[]") }
    }

    @Test fun duplicateKeysRejectEitherOrderAndIdenticalValuesInBothFormats() {
        val remaining = fullContent().apply { remove(KEY_HOME_HANDLE_ANIM) }.toString().drop(1)
        for ((first, last) in listOf("null" to "true", "true" to "null", "false" to "true", "true" to "true")) {
            val fields = "\"$KEY_HOME_HANDLE_ANIM\":$first,\"\\u0063hen_home_handle_anim\":$last"
            duplicate(legacy("{$fields}"))
            duplicate(snapshot("{$fields,$remaining"))
            duplicate("""[{"name":"$PREFS_GROUP","content":{"$KEY_HOME_HANDLE_ANIM":$first}},
                {"name":"\u0063hen_main_settings","content":{"\u0063hen_home_handle_anim":$last}}]""")
        }
    }

    @Test fun duplicateIntegersCannotMaskAnOutOfRangeValue() {
        val key = "home_handle_setting_offsety_home"
        val remaining = fullContent().apply { remove(key) }.toString().drop(1)
        for ((first, last) in listOf(-16 to 0, 0 to 51)) {
            val fields = "\"$key\":$first,\"$key\":$last"
            duplicate(legacy("{$fields}"))
            duplicate(snapshot("{$fields,$remaining"))
        }
    }

    @Test fun rejectsDuplicatesInMetadataAndNestedOrIgnoredObjects() {
        val full = snapshot(fullContent().toString())
        for (extra in listOf("\"format\":\"bad\"", "\"ver\\u0073ion\":2", "\"name\":\"other\"", "\"content\":{}")) {
            duplicate("{$extra,${full.drop(1)}")
        }
        duplicate("""[{"name":"other","name":"$PREFS_GROUP","content":{"$KEY_HOME_HANDLE_ANIM":true}}]""")
        duplicate(withExtra("""[{"inner":{"x":null,"x":0}}]"""))
        duplicate(withExtra("""{"😀":1,"\uD83D\uDE00":2}"""))
        val ignored = """{"name":"other","content":{"ignored":1,"ignored":2}}"""
        duplicate("[$ignored,${legacy("""{"$KEY_HOME_HANDLE_ANIM":true}""").drop(1)}")
    }

    @Test fun disjointPatchesMergeOnlyForOurGroupAndIgnoreUnrelatedKeys() {
        val input = """[
            {"name":"other","content":{"$KEY_HOME_HANDLE_ANIM":"unrelated"}},
            {"name":"$PREFS_GROUP","content":{"$KEY_HOME_HANDLE_ANIM":true,"unknown":1}},
            {"name":"$PREFS_GROUP","content":{"unknown":2,"hide_launcher_icon":true}},
            {"name":"$PREFS_GROUP","content":{"home_handle_setting_offsety_home":-15,"unknown":3}}
        ]"""
        assertEquals(mapOf(KEY_HOME_HANDLE_ANIM to true, "home_handle_setting_offsety_home" to -15), BackupCodec.decode(input))
        rejected(legacy("""{"unknown":1,"hide_launcher_icon":true}"""))
        rejected(legacy("""{"$KEY_HOME_HANDLE_ANIM":true}""").replace(PREFS_GROUP, "other"))
    }

    @Test fun checksVersionAndGroupShapeEvenWhenRecognizedFieldsAreValid() {
        val content = fullContent().toString()
        for (version in listOf("null", "true", "2", "1.0", "1e0", "\"1\"", "[]", "{}")) {
            rejected(snapshot(content, version))
        }
        rejected(snapshot(content).replace("HyperNavBar.snapshot", "another.format"))
        rejected(snapshot(content).replace(PREFS_GROUP, "other"))
        rejected(snapshot("[]"))
        val group = """{"name":"$PREFS_GROUP","content":{"$KEY_HOME_HANDLE_ANIM":true}}"""
        for (bad in listOf("null", "[]", "{}", """{"name":3,"content":{}}""", """{"name":"$PREFS_GROUP","content":[]}""")) {
            rejected("[$group,$bad]")
        }
    }

    @Test fun validatesRecognizedTypesAndRangesInCompleteAndSparseDocuments() {
        val offset = "home_handle_setting_offsety_home"
        for ((key, invalid) in listOf(
            KEY_HOME_HANDLE_ANIM to listOf("1", "\"true\"", "{}", "[]", "null"),
            offset to listOf("-16", "51", "0e0", "0.0", "-2147483649", "null", "false", "\"0\"")
        )) {
            val remaining = fullContent().apply { remove(key) }.toString().drop(1)
            for (value in invalid) {
                rejected(snapshot("""{"$key":$value,$remaining"""))
                rejected(legacy("""{"$key":$value}"""))
            }
        }
    }

    @Test fun rejectsNonJsonSyntaxEvenInIgnoredFields() {
        for (value in listOf(
            "01", "-01", "+1", ".5", "1.", "-", "1e", "1e-", "1e+-1", "1٢", "0x10", "NaN", "Infinity",
            "TRUE", "'x'", "/*comment*/1", "[true,]", "[1,,2]", "[1 2]", "{x:0}", "{\"x\":0,}", "{\"x\"=1}",
            "\"a\nb\"", "\"\u0000\"", "\"\\x61\"", "\"\\u12\"", "\"\\u+061\"", "\"\\u-061\"", "\"\\u００６１\"",
            "\"\\u٠٠٦١\"", "\"\\uD83D\"", "\"\\uDE00\"", "\"\\uD83Dx\"", "\u00a0true"
        )) rejected(withExtra(value))
        for (suffix in listOf("\u0000", "//comment", "{}")) rejected(withExtra("null") + suffix)
        for (truncated in listOf("", "[", "{", "\"", "\"\\", "\"\\u00")) rejected(truncated)
    }

    @Test fun acceptsValidEscapesAndIndependentObjectsInUnknownMetadata() {
        val extra = """[{"a":"\"\\\/\b\f\n\r\t\u0000\uD83D\uDE00"},{"a":[null,false,0,-0,-1.23E+4,1e-2]}]"""
        val text = " \r\n\t" + withExtra(extra).replace(KEY_HOME_HANDLE_ANIM, "\\u0063hen_home_handle_anim") + "\n"
        assertEquals(mapOf(KEY_HOME_HANDLE_ANIM to true), BackupCodec.decode(text))
        val full = snapshot(fullContent().toString())
        assertEquals(BackupCodec.decode(full), BackupCodec.decode("""{"extra":$extra,${full.drop(1)}"""))
    }

    @Test fun boundsContainerDepthAndDoesNotCoerceHugeNumbers() {
        fun nested(n: Int) = "[".repeat(n) + "0" + "]".repeat(n)
        // The legacy array, group and content already account for three containers.
        assertEquals(mapOf(KEY_HOME_HANDLE_ANIM to true), BackupCodec.decode(withExtra(nested(61))))
        rejected(withExtra(nested(62)))
        rejected(withExtra("{\"a\":".repeat(10000) + "true" + "}".repeat(10000)))
        val digits = "9".repeat(100000)
        for (value in listOf(digits, "0.$digits", "1e+$digits")) {
            assertEquals(mapOf(KEY_HOME_HANDLE_ANIM to true), BackupCodec.decode(withExtra(value)))
            rejected(legacy("""{"home_handle_setting_offsety_home":$value}"""))
        }
    }

    @Test fun directDecodeUsesActualUtf8BytesAndStreamRejectsInvalidSequences() {
        val base = withExtra("\"中文😀\"")
        val exact = base + " ".repeat(BackupCodec.MAX_BYTES - base.toByteArray(Charsets.UTF_8).size)
        assertEquals(mapOf(KEY_HOME_HANDLE_ANIM to true), BackupCodec.decode(exact))
        rejected("$exact ")
        for (bytes in listOf(listOf(0xc0, 0xaf), listOf(0xed, 0xa0, 0x80), listOf(0xf0, 0x9f))) {
            assertThrows(java.nio.charset.CharacterCodingException::class.java) {
                BackupCodec.readBounded(ByteArrayInputStream(bytes.map { it.toByte() }.toByteArray()))
            }
        }
    }

    @Test fun enforcesActualByteLimitAndStrictUtf8() {
        val exact = ByteArray(BackupCodec.MAX_BYTES) { 32 }
        assertEquals(exact.size, BackupCodec.readBounded(ByteArrayInputStream(exact)).length)
        assertThrows(IllegalArgumentException::class.java) {
            BackupCodec.readBounded(ByteArrayInputStream(ByteArray(BackupCodec.MAX_BYTES + 1)))
        }
        assertThrows(java.nio.charset.CharacterCodingException::class.java) {
            BackupCodec.readBounded(ByteArrayInputStream(byteArrayOf(0xc3.toByte(), 0x28)))
        }
    }
}
