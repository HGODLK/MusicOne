package com.musicone.playerstyle

/** 脚本只能写当前方案声明的标量。图片继续走系统选择器，不会传入脚本。 */
internal class ScriptSettings(private val style: String, private val definitions: List<MscsSettingDefinition>) {
    private val allowed = definitions.filter { it.type != MscsSettingType.IMAGE }.associateBy { it.key }
    private var previous: Map<String, Any>? = null
    var snapshot = ""
        private set

    fun refresh(values: Map<String, Any>) {
        if (previous === values) return
        previous = values
        snapshot = buildString {
            for ((key, def) in allowed) {
                val value = values[key] ?: def.defaultValue
                val kind = when (def.type) {
                    MscsSettingType.SWITCH -> "boolean"
                    MscsSettingType.SLIDER -> "number"
                    else -> "string"
                }
                val field = "$value"
                if (field.length > 256 || field.any { it < ' ' }) continue
                val row = "$key\t$kind\t$field\n"
                append(row)
            }
        }
    }

    fun commit(store: MscsValueStore, changes: List<List<String>>): Boolean {
        if (changes.size !in 1..MSCS_MAX_SETTING_COUNT || style == com.musicone.playerstyle.preview.PREVIEW_STYLE_KEY) return false
        val updates = linkedMapOf<String, Any>()
        for (args in changes) {
            val key = args.getOrNull(1) ?: return false
            val def = allowed[key] ?: return false
            if (args.first() == "prefReset" && args.size == 2) {
                updates[key] = def.defaultValue
                continue
            }
            if (args.size != 4 || args[0] != "prefSet") return false
            val raw = args[3]
            updates[key] = when (def.type) {
                MscsSettingType.SWITCH -> raw.toBooleanStrictOrNull()?.takeIf { args[2] == "boolean" }
                MscsSettingType.SLIDER -> raw.toFloatOrNull()?.takeIf {
                    args[2] == "number" && it.isFinite() && it in def.min..def.max
                }
                MscsSettingType.CHOICE -> raw.takeIf { args[2] == "string" && it in def.options && it.length <= 256 }
                MscsSettingType.COLOR -> raw.takeIf { args[2] == "string" && color.matches(it) }
                MscsSettingType.IMAGE -> null
            } ?: return false
        }
        refresh(store.updateAll(style, definitions, updates))
        return true
    }

    private companion object {
        val color = Regex("#(?:[0-9a-fA-F]{6}|[0-9a-fA-F]{8})")
    }
}

// 由宿主随包提供的局部库，读写都通过隔离进程的文本消息完成。
internal fun scriptWithSettings(source: ByteArray): ByteArray {
    val header = """
        local values = {}
        local settings = table.freeze({
            get = function(key) return values[key] end,
            set = function(key, value) emit("prefSet", key, type(value), tostring(value)) end,
            reset = function(key) emit("prefReset", key) end,
        })
        local callback = (function()
    """.trimIndent()
    val footer = """
        end)()
        return function(input)
            local pos = string.find(input, "\n", 1, true)
            if pos then
                table.clear(values)
                for key,kind,v in string.gmatch(input:sub(pos+1), "([^\t\n]+)\t(%a+)\t([^\n]*)\n") do
                    if kind=="number" then values[key]=tonumber(v)
                    elseif kind=="boolean" then values[key]=v=="true"
                    else values[key]=v end
                end
                input=input:sub(1,pos-1)
            end
            callback(input)
        end
    """.trimIndent()
    return (header + "\n").encodeToByteArray() + source + ("\n" + footer).encodeToByteArray()
}
