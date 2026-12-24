package com.musicone.playerstyle

/** 具名视图沿用同一份受控事件，脚本不能直接取得宿主对象。 */
internal fun namedScriptInput(source: ByteArray, lyrics: Boolean = false, logic: Boolean = false): ByteArray {
    val start = """
        local state = {}
        local function setVariable(name, value) emit("var", name, tostring(value)) end
        local callback = (function()
    """.trimIndent()
    val reader = if (lyrics) lyricReader else "return function(raw)"
    val lyricField = if (lyrics) "lyrics={lines=lines,state=s[58],lineLeadMs=n(59),wordLeadMs=n(60)," +
        "currentIndex=n(61),seekPositionMs=tonumber(s[62]),seekIndex=tonumber(s[63]),positionMs=n(10)}," else ""
    // 包装后的源码参与存储键计算，视口模式必须保持原有字节，不能多出空行。
    val frameFields = if (logic) {
        "frame={elapsedMs=n(#s-3),deltaMs=n(#s-2),progress=n(#s-1),seekMs=tonumber(s[#s])},\n                "
    } else ""
    val end = """
        end)()
        $reader
            local s = string.split(raw, "\t")
            local function n(i) return tonumber(s[i]) or 0 end
            callback({
                ${lyricField}type=s[1], state=state, setVariable=setVariable,
                ${frameFields}page={id=s[2],mode=s[3],index=n(4),count=n(5),action=s[6],title=s[7],detail=s[8],depth=n(9)},
                player={position=n(10),duration=n(11),title=s[15],artist=s[16],playing=s[17]=="true",mode=s[39]},
                idleMs=n(12),overlayMs=n(13),seekSeconds=n(14),timestamp=n(19),memory=s[20],storage=s[21],
                gesture={x=n(22),y=n(23),dx=n(24),dy=n(25),angle=n(26),rotation=n(27),scale=n(28),velocity=n(29),pressed=n(30)>0},
                insets={left=n(31),top=n(32),right=n(33),bottom=n(34)},
                audio={level=n(18),bass=n(35),mid=n(36),treble=n(37),beat=n(38)},
                line={singer=s[40],singerIndex=n(41),singerCount=n(42),chorus=n(43)>0,background=n(44)>0,
                      enter=n(50),focus=n(51),leave=n(52),progress=n(53),elapsed=n(54),remaining=n(55),duration=n(56)},
                gap={active=n(45)>0,progress=n(46),duration=n(47),remaining=n(48),intro=n(49)>0,elapsed=n(57)}
            })
        end
    """.trimIndent()
    return (start + "\n").encodeToByteArray() + source + ("\n" + end).encodeToByteArray()
}

// 歌词数据只进入冻结表，不作为源码执行。内部数据包不触发作品回调。
private val lyricReader = """
    local lines,part={}, ""
    local function decode(s)
        return (s:gsub("%%(%x%x)",function(h) return string.char(tonumber(h,16)) end))
    end
    local function finish()
        local l=lines[#lines]
        if l then table.freeze(l.words) table.freeze(l) end
    end
    return function(raw)
        if raw:byte(1)==0 then
            if raw:sub(2,2)=="+" then part=part..raw:sub(3) return end
            local a=string.split(part..raw:sub(3),"\t")
            part=""
            local i=1
            while i<#a do
                local k=a[i]
                if k=="R" then lines={} i+=1
                elseif k=="L" then
                    finish()
                    table.insert(lines,{timeMs=tonumber(a[i+1]),text=decode(a[i+2]),translation=decode(a[i+3]),
                        transliteration=decode(a[i+4]),words={}})
                    i+=5
                elseif k=="W" then
                    table.insert(lines[#lines].words,table.freeze({startMs=tonumber(a[i+1]),endMs=tonumber(a[i+2]),text=decode(a[i+3])}))
                    i+=4
                else finish() table.freeze(lines) i+=1 end
            end
            return
        end
""".trimIndent()
