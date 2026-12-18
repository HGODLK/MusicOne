package com.musicone.playerstyle

/** 具名视图沿用同一份受控事件，脚本不能直接取得宿主对象。 */
internal fun namedScriptInput(source: ByteArray): ByteArray {
    val start = """
        local state = {}
        local function setVariable(name, value) emit("var", name, tostring(value)) end
        local callback = (function()
    """.trimIndent()
    val end = """
        end)()
        return function(raw)
            local s = string.split(raw, "\t")
            local function n(i) return tonumber(s[i]) or 0 end
            callback({
                type=s[1], state=state, setVariable=setVariable,
                page={id=s[2],mode=s[3],index=n(4),count=n(5),action=s[6],title=s[7],detail=s[8],depth=n(9)},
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
