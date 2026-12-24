package com.music.bitchord.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * [REBITCHORD-PATCH] LX（洛雪）自定义音源脚本的本地库。
 *
 * 一个脚本就是一个 JS 文件（LX Music 自定义音源规范）：头部注释里
 * `@name` `@author` `@version` `@description` 声明元数据，`lx.on("request", ...)`
 * 注册处理器，`lx.send("inited", { sources })` 声明支持的平台与音质。
 * 运行时见 [com.music.bitchord.data.sources.module.LxScriptRuntime]——
 * QuickJS 沙箱 + lx API 桥，源协议与洛雪移动端一致。
 *
 * 存储是一个 JSON 文档（脚本本体可能是几百 KB，正好是 SharedPreferences
 * 舒适区），流经 [StateFlow] 让源屏幕与运行时看到同一份真相。脚本不是
 * 秘密（从公开渠道获得），不进加密 prefs。
 */
object LxScriptStore {

    data class LxScript(
        val id: String,
        val name: String,
        val author: String,
        val version: String,
        val description: String,
        /** 支持 LX 事件的完整脚本本体。 */
        val code: String,
        val enabled: Boolean,
        val addedAtMs: Long,
    )

    private const val PREF_NAME = "rebitchord_lx_scripts"
    private const val KEY_SCRIPTS = "scripts_json"
    private const val MAX_SCRIPTS = 8
    private const val MAX_CODE_CHARS = 1_500_000

    private lateinit var prefs: SharedPreferences
    private val lock = Any()

    private val _scripts = MutableStateFlow<List<LxScript>>(emptyList())
    val scripts: StateFlow<List<LxScript>> = _scripts.asStateFlow()

    fun init(context: Context) {
        synchronized(lock) {
            prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            _scripts.value = decode(prefs.getString(KEY_SCRIPTS, null))
        }
    }

    private fun decode(raw: String?): List<LxScript> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                LxScript(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    author = o.optString("author"),
                    version = o.optString("version"),
                    description = o.optString("description"),
                    code = o.optString("code"),
                    enabled = o.optBoolean("enabled", true),
                    addedAtMs = o.optLong("addedAtMs"),
                )
            }.filter { it.id.isNotBlank() && it.code.isNotBlank() }
        }.getOrDefault(emptyList())
    }

    private fun persist(list: List<LxScript>) {
        val arr = JSONArray()
        list.forEach { s ->
            arr.put(
                JSONObject()
                    .put("id", s.id)
                    .put("name", s.name)
                    .put("author", s.author)
                    .put("version", s.version)
                    .put("description", s.description)
                    .put("code", s.code)
                    .put("enabled", s.enabled)
                    .put("addedAtMs", s.addedAtMs),
            )
        }
        synchronized(lock) {
            prefs.edit().putString(KEY_SCRIPTS, arr.toString()).apply()
            _scripts.value = list
        }
    }

    /**
     * 导入脚本正文，解析头部元数据后入库。同名同版本视为更新而不是新增。
     * 返回入库后的条目，或者失败原因（太长、不是 LX 脚本）。
     */
    fun import(code: String): ImportResult {
        val trimmed = code.trim()
        if (trimmed.length > MAX_CODE_CHARS) {
            return ImportResult.Error("Script too large")
        }
        val header = parseHeader(trimmed)
        if (header.name.isBlank()) {
            // 洛雪脚本头部必带 @name；缺失说明这不是 LX 脚本——运行时也
            // 起不来，早拒早好。
            return ImportResult.Error("Not a LX music-source script (missing @name header)")
        }
        val scripts = _scripts.value.toMutableList()
        val existing = scripts.firstOrNull { it.name == header.name && it.version == header.version }
        val entry = LxScript(
            id = existing?.id ?: "lx-" + java.util.UUID.randomUUID().toString().take(8),
            name = header.name,
            author = header.author,
            version = header.version,
            description = header.description,
            code = trimmed,
            enabled = existing?.enabled ?: true,
            addedAtMs = existing?.addedAtMs ?: System.currentTimeMillis(),
        )
        if (existing != null) {
            scripts[scripts.indexOf(existing)] = entry
        } else {
            if (scripts.size >= MAX_SCRIPTS) {
                return ImportResult.Error("At most $MAX_SCRIPTS scripts can be stored")
            }
            scripts.add(entry)
        }
        persist(scripts)
        return ImportResult.Imported(entry)
    }

    fun setEnabled(id: String, enabled: Boolean) {
        val scripts = _scripts.value.toMutableList()
        val index = scripts.indexOfFirst { it.id == id }
        if (index < 0) return
        scripts[index] = scripts[index].copy(enabled = enabled)
        persist(scripts)
    }

    fun remove(id: String) {
        persist(_scripts.value.filterNot { it.id == id })
    }

    fun get(id: String): LxScript? = _scripts.value.firstOrNull { it.id == id }

    fun enabled(): List<LxScript> = _scripts.value.filter { it.enabled }

    sealed interface ImportResult {
        data class Imported(val script: LxScript) : ImportResult
        data class Error(val reason: String) : ImportResult
    }

    /**
     * 解析洛雪脚本头部的 `@key value` 元数据。
     *
     * 头部必须是文件开头的第一个块注释；键值按第一个空白切分，与
     * LX Music 自己的解析一致。首个出现的键生效——与洛雪一致，后面的
     * 重复声明不覆盖。
     */
    fun parseHeader(script: String): Header {
        val start = script.indexOf("/*")
        if (start < 0 || script.substring(0, start).trim().isNotEmpty()) return Header()
        val end = script.indexOf("*/", start + 2)
        if (end < 0) return Header()
        var name = ""
        var author = ""
        var version = ""
        var description = ""
        for (rawLine in script.substring(start + 2, end).lineSequence()) {
            val line = rawLine.trimStart(' ', '*', '!').trim()
            if (!line.startsWith("@")) continue
            val rest = line.substring(1)
            val sp = rest.indexOfFirst { it.isWhitespace() }
            val key = if (sp < 0) rest else rest.substring(0, sp)
            val value = if (sp < 0) "" else rest.substring(sp).trim()
            when (key) {
                "name" -> if (name.isBlank()) name = value
                "author" -> if (author.isBlank()) author = value
                "version" -> if (version.isBlank()) version = value
                "description" -> if (description.isBlank()) description = value
            }
        }
        return Header(name, author, version, description)
    }

    data class Header(
        val name: String = "",
        val author: String = "",
        val version: String = "",
        val description: String = "",
    )
}
