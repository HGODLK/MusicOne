-- 七种玩法共用液晶屏、按键和存档。所有坐标都相对屏幕，音乐控制仍在外层。
local games = {}
local order = {"brick","snake","cards","quiz","stars","maze","space"}
local records = {}
local g, game, position
local ink, paper, mid, shade = "#1A352F", "#DEE8CB", "#527466", "#B4CAA9"
local abs, min, max, floor, clamp = math.abs, math.min, math.max, math.floor, math.clamp
local function rect(x,y,w,h,c)
    emit("rect",c or ink,x,y,w,h)
end
local function oval(x,y,w,h,c)
    emit("oval",c or ink,x,y,w,h)
end
local function text(x,y,size,label,c)
    emit("text",c or ink,x,y,size,label)
end
local function short(str,n)
    local last = utf8.offset(str,n+1)
    return last and string.sub(str,1,last-1).."…" or str
end
local function points(n)
    g.score += n
    records[game] = max(records[game] or 0, g.score)
end
local function save()
    local scores = {}
    for _,id in ipairs(order) do table.insert(scores, records[id] or 0) end
    emit("save",table.concat(scores,","))
end
local function finish(win)
    g.phase = win and "won" or "lost"
end
local function move(d)
    g.x = clamp(g.x+d*.049,.10,.90)
end
local function paddle()
    rect(g.x-.096,.887,.192,.036)
    rect(g.x-.076,.891,.152,.009,mid)
end
local function start(id)
    game = id
    g = {phase="ready",score=0,x=.5,ticks=0}
    games[id].init()
end

games.stars = {
    title="接星星", tip="转动滚轮移动接盘，别漏掉星星", ms=33,
    init=function() g.y=.24; g.star=.5 end,
    turn=move,
    tick=function()
        g.y += .012 + min(g.score,20)*.0008
        if g.y >= .887 then
            if abs(g.x-g.star)>.108 then finish(false); return end
            points(1)
            g.y,g.star=.235,math.random(10,90)/100
        end
    end,
    draw=function()
        for i=1,9 do
            local x,y=(i*37%94)/100, .16+((i*11+g.ticks*.28)%65)/100
            rect(x,y,.006,.009,shade)
        end
        text(g.star-.029,g.y,.09,"★")
        paddle()
    end
}

games.brick = {
    title="打砖块", tip="滚轮移动挡板，中心键发球", ms=28,
    init=function()
        g.bx,g.by,g.vx,g.vy=.5,.85,.009,-.021
        g.blocks=table.create(32,1)
        g.life=3
    end,
    turn=move,
    tick=function()
        local ox,oy=g.bx,g.by
        local x,y=ox+g.vx,oy+g.vy
        if x<.017 or x>.983 then g.vx=-g.vx; x=clamp(x,.017,.983) end
        if y<.17 then g.vy=abs(g.vy); y=.17 end
        for i,v in ipairs(g.blocks) do
            if v==0 then continue end
            local left,top=.034+((i-1)%8)*.118,.208+floor((i-1)/8)*.064
            if x>=left-.012 and x<=left+.12 and y>=top-.017 and y<=top+.067 then
                if ox<left-.012 or ox>left+.12 then g.vx=-g.vx; x=ox
                else g.vy=-g.vy; y=oy end
                g.blocks[i]=0
                points(10)
                if g.score==320 then finish(true) end
                break
            end
        end
        if oy<.87 and y>=.87 and abs(x-g.x)<.107 then
            g.vx=clamp((x-g.x)*.195,-.019,.019)
            if abs(g.vx)<.003 then g.vx=.003 end
            g.vy=-math.sqrt(.00063-g.vx*g.vx)
            y=.869
        elseif y>.985 then
            g.life-=1
            if g.life==0 then finish(false)
            else g.phase="serve"; x,y,g.vx,g.vy=g.x,.85,.009,-.021 end
        end
        g.bx,g.by=x,y
    end,
    draw=function()
        for i,v in ipairs(g.blocks) do
            if v==1 then
                local r=floor((i-1)/8)
                rect(.034+((i-1)%8)*.118,.208+r*.064,.108,.05,r%2==0 and ink or mid)
            end
        end
        oval(g.bx-.012,g.by-.017,.024,.034)
        paddle()
        for i=1,g.life do rect(.02+i*.026,.96,.018,.014,mid) end
    end
}

local dirs={1,18,-1,-18}
local function food()
    local startAt=math.random(0,161)
    for k=0,161 do
        local p=(startAt+k)%162
        if not table.find(g.body,p) then g.food=p; return end
    end
end
games.snake = {
    title="贪吃蛇",tip="滚轮每格转向 90°，避开边界",
    ms=240,
    init=function()
        g.body={78,77,76}
        g.dir=1; g.turn=0; g.food=83
    end,
    turn=function(d)
        if g.turn==0 then g.turn=d end
    end,
    tick=function()
        g.dir=(g.dir-1+g.turn)%4+1
        g.turn=0
        local head=g.body[1]
        local nextCell=head+dirs[g.dir]
        if nextCell<0 or nextCell>=162 or abs(nextCell%18-head%18)>1 then finish(false); return end
        if nextCell~=g.food then table.remove(g.body) end
        if table.find(g.body,nextCell) then finish(false); return end
        table.insert(g.body,1,nextCell)
        if nextCell==g.food then
            points(1)
            if #g.body>=70 then finish(true) else food() end
        end
    end,
    draw=function()
        rect(.026,.17,.948,.776,mid)
        rect(.032,.179,.936,.756,paper)
        for i,p in ipairs(g.body) do
            rect(.035+p%18*.052,.183+floor(p/18)*.084,.046,.075,i==1 and ink or mid)
        end
        oval(.039+g.food%18*.052,.19+floor(g.food/18)*.084,.038,.061)
    end
}

-- 七列接龙：移走与底牌点数相邻的牌，无法接续时翻牌。
local faces={"A","2","3","4","5","6","7","8","9","10","J","Q","K"}
local suits={"♠","♥","♣","♦"}
local function rank(n) return (n-1)%13+1 end
local function canPlay(n)
    if not n then return false end
    local diff=abs(rank(n)-rank(g.base))
    return diff==1 or diff==12
end
local function card(x,y,n,selected)
    rect(x,y,.112,.211,selected and ink or mid)
    rect(x+.005,y+.008,.102,.195,selected and ink or paper)
    text(x+.014,y+.086,.075,faces[rank(n)],selected and paper or ink)
    text(x+.052,y+.178,.075,suits[math.ceil(n/13)],selected and paper or mid)
end
games.cards = {
    title="纸牌接龙",tip="相差一点即可接牌，A 与 K 相邻",
    init=function()
        g.deck={}
        for i=1,52 do
            local j=math.random(1,i)
            g.deck[i]=g.deck[j] or i
            g.deck[j]=i
        end
        g.base=table.remove(g.deck)
        g.cursor=1
        g.left=table.create(7,5)
    end,
    turn=function(d) g.cursor=(g.cursor-1+d)%8+1; g.bad=0 end,
    select=function()
        local i=g.cursor
        if i==8 and #g.deck>35 then g.base=table.remove(g.deck)
        elseif i<8 and g.left[i]>0 and canPlay(g.deck[5*(i-1)+g.left[i]]) then
            g.base=g.deck[5*(i-1)+g.left[i]]
            g.left[i]-=1
            points(1)
        else g.bad=1; return end
        g.bad=0
        if g.score==35 then finish(true); return end
        if #g.deck==35 then
            for k,n in ipairs(g.left) do
                if n>0 and canPlay(g.deck[5*(k-1)+n]) then return end
            end
            finish(false)
        end
    end,
    draw=function()
        for i,n in ipairs(g.left) do
            local x=.034+(i-1)*.137
            for k=1,n-1 do rect(x,.19+(k-1)*.032,.112,.023,mid) end
            if n>0 then card(x,.19+(n-1)*.032,g.deck[(i-1)*5+n],i==g.cursor)
            else rect(x,.31,.112,.012,shade) end
            if i==g.cursor then rect(x,.556,.112,.012) end
        end
        card(.444,.64,g.base,false)
        rect(.05,.665,.245,.15,g.cursor==8 and ink or shade)
        text(.073,.762,.059,"翻牌 "..(#g.deck-35),g.cursor==8 and paper or ink)
        text(.605,.757,.052,g.bad==1 and "此牌不可接" or "底牌 ±1")
        text(.05,.952,.05,"中心键出牌 · 转至第八格翻牌 · 点屏暂停",mid)
    end
}

local offsets={1,11,-1,-11}
local arrows={"→","↓","←","↑"}
local function wallOpen(cell,d)
    return bit32.btest(g.pass[cell],2^(d-1))
end
games.maze = {
    title="迷宫",tip="滚轮选方向，中心键前进到右下角",
    init=function()
        g.pass=table.create(66,0)
        local stack={1}
        while #stack>0 do
            local cell=stack[#stack]
            local choices={}
            for d,step in ipairs(offsets) do
                local n=cell+step
                if g.pass[n]==0 and n~=1 and abs((n-1)%11-(cell-1)%11)<=1 then
                    table.insert(choices,d)
                end
            end
            if #choices==0 then table.remove(stack)
            else
                local d=choices[math.random(1,#choices)]
                local n=cell+offsets[d]
                g.pass[cell]+=2^(d-1)
                g.pass[n]=2^((d+1)%4)
                table.insert(stack,n)
            end
        end
        g.cell,g.moves,g.dir=1,0,wallOpen(1,1) and 1 or 2
    end,
    turn=function(d) g.dir=(g.dir-1+d)%4+1 end,
    select=function()
        if not wallOpen(g.cell,g.dir) then return end
        g.cell+=offsets[g.dir]
        g.moves+=1
        if g.cell==66 then points(max(1,200-g.moves)); finish(true)
        elseif not wallOpen(g.cell,g.dir) then
            for _,d in ipairs({g.dir%4+1,(g.dir+2)%4,(g.dir+1)%4+1}) do
                if wallOpen(g.cell,d) then g.dir=d; break end
            end
        end
    end,
    draw=function()
        rect(.06,.18,.885,.009)
        rect(.06,.18,.006,.66)
        for i=1,66 do
            local x,y=.06+(i-1)%11*.08,.18+floor((i-1)/11)*.11
            if not wallOpen(i,1) then rect(x+.08,y,.006,.119) end
            if not wallOpen(i,2) then rect(x,y+.11,.086,.009) end
            if i==66 then rect(x+.016,y+.02,.052,.075,mid) end
            if i==g.cell then
                rect(x+.009,y+.011,.068,.093,shade)
                text(x+.013,y+.083,.081,arrows[g.dir])
            end
        end
        text(.06,.95,.059,g.moves.." 步       方向 "..arrows[g.dir].."       点屏暂停")
    end
}

local function spawn()
    g.enemy=math.random(9,91)/100
    g.y=.215
    g.drift=math.random(-4,4)/1000
end
games.space = {
    title="太空射击",tip="滚轮移动，中心键射击，点屏暂停",ms=32,
    init=function() g.life=3; g.shots={}; spawn() end,
    turn=move,
    select=function()
        if #g.shots<8 then table.insert(g.shots,g.x); table.insert(g.shots,.812) end
    end,
    tick=function()
        g.y+=.007+min(25,g.score/10)*.00043
        g.enemy+=g.drift
        if g.enemy<.06 or g.enemy>.94 then g.drift=-g.drift end
        for i=#g.shots,2,-2 do
            local x,y=g.shots[i-1],g.shots[i]-.04
            g.shots[i]=y
            local hit=abs(x-g.enemy)<.052 and abs(y-g.y)<.052
            if hit or y<.15 then table.remove(g.shots,i); table.remove(g.shots,i-1) end
            if hit then points(10); spawn(); break end
        end
        if g.y>=.853 then
            g.life-=1
            if g.life==0 then finish(false) else spawn() end
        end
    end,
    draw=function()
        rect(0,.145,1,.855,ink)
        for i=1,15 do rect((i*47%99)/100,.16+(i*17+g.ticks*.58)%80/100,.005,.009,mid) end
        for i=2,#g.shots,2 do rect(g.shots[i-1]-.004,g.shots[i],.009,.04,paper) end
        local x,y=g.enemy,g.y
        rect(x-.043,y-.018,.086,.042,shade)
        rect(x-.021,y-.042,.042,.023,shade)
        rect(x-.025,y-.004,.05,.012)
        for _,d in ipairs({-1,1}) do
            rect(x+d*.043-.007,y+.014,.014,.03,shade)
            rect(g.x+d*.034-.013,.873,.026,.048,paper)
        end
        rect(g.x-.021,.85,.042,.063,paper)
        rect(g.x-.006,.814,.012,.055,paper)
        text(.022,.966,.045,"护盾 "..g.life,shade)
    end
}

-- 从队列取不同标题；实际切歌只由中心键确认。计时器只更新题面。
local function quizLoad()
    g.phase="load"
    g.wait,g.attempt,g.options,g.ids=0,0,{},{}
    emit("push","queue")
end
local function quizTick(s)
    local page,n,i,title=s[2],tonumber(s[5]),tonumber(s[4]),s[7]
    if g.phase=="load" then
        g.wait+=1
        if g.wait>48 then g.phase="empty"; return end
        if page~="queue" or n<2 or title=="" then return end
        if not g.target then
            g.target=math.random(0,n-1)
            emit("cursor",g.target)
            return
        end
        if i~=g.target then return end
        if g.chosen then
            if title~=g.options[g.chosen] then g.phase="empty" else g.phase="listen" end
            return
        end
        if not table.find(g.options,title) then
            table.insert(g.options,title)
            table.insert(g.ids,i)
        end
        g.attempt+=1
        if #g.options>=3 or g.attempt>=min(n,16) then
            if #g.options<2 then g.phase="empty"; return end
            g.chosen=math.random(1,#g.options)
            if g.options[g.chosen]==s[15] then g.chosen=g.chosen%#g.options+1 end
            g.target=g.ids[g.chosen]
        else g.target=(i+1)%n end
        emit("cursor",g.target)
    elseif g.phase=="buffer" then
        g.wait+=1
        if s[15]==g.options[g.chosen] and s[17]=="true" then
            g.phase="run"; g.start=tonumber(s[19]); g.time=15
        elseif g.wait>80 then g.phase="changed" end
    elseif g.phase=="run" then
        if s[15]~=g.options[g.chosen] then g.phase="changed"; return end
        g.time=clamp(15-floor((tonumber(s[19])-g.start)/1000),0,15)
        if g.time==0 then g.phase="answer"; g.right=false end
    end
end
games.quiz = {
    title="音乐竞猜",tip="中心键随机播放队列歌曲，限时猜歌",ms=120,
    init=function() g.cursor=1 end,
    turn=function(d) g.cursor=(g.cursor-1+d)%#g.options+1 end,
    select=function()
        g.right=g.cursor==g.chosen
        if g.right then points(g.time*10) end
        g.phase="answer"
    end,
    draw=function()
        if g.phase=="load" or g.phase=="buffer" then
            text(.1,.48,.072,g.phase=="load" and "正在从队列出题…" or "正在等待播放…")
        elseif g.phase=="listen" then
            text(.08,.39,.091,"听歌猜曲名")
            text(.08,.56,.056,"按中心键播放随机歌曲")
            text(.08,.71,.054,"限时 15 秒，答题后音乐继续",mid)
        elseif g.phase=="run" then
            rect(.06,.202,.88,.026,shade)
            rect(.06,.202,.88*g.time/15,.026)
            for i,v in ipairs(g.options) do
                local y=.28+(i-1)*.17
                if i==g.cursor then rect(.05,y,.9,.15) end
                text(.075,y+.096,.060,i.."  "..short(v,13),i==g.cursor and paper or ink)
            end
            text(.06,.923,.057,g.time.." 秒     滚轮选歌 · 中心键确认")
        elseif g.phase=="answer" then
            text(.07,.38,.088,g.right and "答对了" or (g.time==0 and "时间到" or "答案是"))
            text(.07,.55,.062,short(g.options[g.chosen],14))
            text(.07,.794,.056,"中心键下一题 · MENU 返回",mid)
        elseif g.phase=="empty" or g.phase=="changed" then
            text(.055,.42,.06,g.phase=="empty" and "请在队列放入至少两个不同歌名" or "播放已变化，请重新出题")
            text(.055,.63,.056,"中心键重试 · MENU 返回",mid)
        end
    end
}

-- 只保存数字、数字列表和局面标记；不把曲名、队列、音源信息写进存档。
local function snapshot()
    if game=="quiz" then return "quiz" end
    local parts={game}
    for k,v in pairs(g) do
        if type(v)=="table" then v=table.concat(v,",") end
        table.insert(parts,k.."="..tostring(v))
    end
    return table.concat(parts,"|")
end
local function restore(data)
    local parts=string.split(data,"|")
    if not games[parts[1]] then return false end
    start(parts[1])
    if game=="quiz" or #parts==1 then return true end
    for i=2,#parts do
        local pair=string.split(parts[i],"=")
        local k,v=pair[1],pair[2]
        if type(g[k])=="table" then
            g[k]={}
            for _,n in ipairs(string.split(v,",")) do
                if tonumber(n) then table.insert(g[k],tonumber(n)) end
            end
        else g[k]=tonumber(v) or v end
    end
    if g.phase=="run" then g.phase="pause" end
    return true
end

local function draw(schedule)
    local spec=games[game]
    rect(0,0,1,1,paper)
    rect(0,0,1,.14,ink)
    text(.032,.099,.071,spec.title,paper)
    text(.45,.096,.062,g.score,paper)
    text(.655,.096,.056,"最高 "..(records[game] or 0),paper)
    spec.draw()
    local phase=g.phase
    local prompt=({ready="中心键开始",pause="已暂停 · 中心键继续",serve="中心键重新发球",
        lost="本局结束 · 中心键重玩",won="过关！中心键再来"})[phase]
    if prompt then
        rect(.061,.322,.892,.426,mid)
        rect(.05,.307,.892,.426,ink)
        rect(.056,.316,.88,.408,paper)
        text(.097,.458,.075,prompt)
        text(.097,.573,.052,spec.tip,mid)
        text(.097,.671,.048,"MENU 返回游戏列表",mid)
    end
    if schedule then
        local ms=0
        if phase=="run" then ms=spec.ms or 0
        elseif phase=="load" then ms=55
        elseif phase=="buffer" then ms=120 end
        if game=="snake" and ms>0 then ms=max(95,ms-7*g.score) end
        emit("timer",ms)
    end
    emit("memory",snapshot())
end

local function inGame(s,key,delta)
    local spec=games[game]
    local tap=string.sub(key,1,4)=="tap:"
    local center=key=="nav:select"
    local phase=g.phase
    if key=="nav:menu" or key=="nav:home" or key=="nav:playing" then
        save()
        emit("memory","")
        emit("clear")
        emit("timer",key=="nav:playing" and 0 or tonumber(s[12]))
        if key=="nav:playing" then emit("reset")
        elseif key=="nav:home" then emit("reset","main")
        elseif s[2]=="queue" and tonumber(s[9])>1 then emit("back")
        elseif s[2]~="games" then emit("reset","games") end
        game,g=nil,nil
        return
    end
    if key=="timer" then
        if game=="quiz" then quizTick(s)
        elseif phase=="run" and spec.tick then g.ticks+=1; spec.tick()
        else return end
    elseif game=="quiz" then
        if center then
            if phase=="listen" then
                if s[2]=="queue" and tonumber(s[4])==g.target and s[7]==g.options[g.chosen] then
                    g.phase="buffer"; g.wait=0
                    emit("row")
                else g.phase="changed" end
            elseif phase=="run" then
                quizTick(s)
                if g.phase=="run" then spec.select(); save() end
            elseif phase=="answer" or phase=="empty" or phase=="changed" or phase=="ready" then
                local score=g.score
                start("quiz"); g.score=score
                if s[2]=="queue" then emit("back") end
                quizLoad()
            end
        elseif delta~=0 and phase=="run" then spec.turn(delta) end
    elseif center or tap then
        if phase=="lost" or phase=="won" then save(); start(game); g.phase="run"
        elseif phase~="run" then g.phase="run"
        elseif tap or not spec.select then g.phase="pause"; save()
        else spec.select() end
    elseif delta~=0 and phase=="run" then spec.turn(delta)
    else return end
    if key~="timer" and g.score>0 and phase=="run" then save() end
    draw(key=="timer" or phase~=g.phase)
end

-- 液晶屏内完成全部设置。滚动时仅预览，中心键确认后写入。
local prefs
local labels={"保留上次位置","滚轮灵敏度","屏幕主题","选中颜色","自动返回播放页","播放模式","收藏当前歌曲","关于","恢复默认设置"}
local themes={"#F8FAFC","#D8E5C3","#F4E3BE","#DCEBF7"}
local themeTitles={"经典银","青玉","琥珀","冰蓝"}
local colors={"#116CBE","#146655","#954423","#633BAC","#A83262","#334353"}
local colorTitles={"海蓝","松绿","赤铜","紫罗兰","莓红","石墨"}
local speeds={36,28,19,15,12}
local speedTitles={"很慢","慢","标准","快","很快"}
local delays={0,10,15,30,45,60,90,120}
local modes={LIST="列表循环",SHUFFLE="随机播放",SINGLE="单曲循环"}
local keys={"resume","step","paper","accent","idleSeconds"}
local choices={[2]=speeds,[3]=themes,[4]=colors,[5]=delays,[9]={false,true}}
local function optionLabel(row,i)
    if row==2 then return speedTitles[i].."  "..speeds[i].."°" end
    if row==3 then return themeTitles[i] end
    if row==4 then return colorTitles[i] end
    if row==5 then return delays[i]==0 and "关闭" or delays[i].." 秒" end
    return i==1 and "取消" or "确认恢复"
end
local function valueLabel(row,mode)
    if row==1 then return settings.get("resume") and "开" or "关" end
    if row==6 then return modes[mode] or "切换" end
    if row>6 then return "›" end
    local val=settings.get(keys[row])
    local i=table.find(choices[row],val)
    if i then return optionLabel(row,i) end
    if row==2 then return math.round(val).."°" end
    if row==5 then return math.round(val).." 秒" end
    return "自定义"
end
local function drawSettings(s)
    local p=prefs
    local row=p.row
    local sub=p.choice~=nil
    local count=sub and #choices[row] or #labels
    local cursor=p.choice or row
    local first=clamp(cursor-3,1,max(1,count-4))
    p.first=first
    local bg=settings.get("paper") or "#F8FAFC"
    local accent=settings.get("accent") or "#116CBE"
    if sub and row==3 then bg=themes[cursor] end
    if sub and row==4 then accent=colors[cursor] end
    local fg="#172634"
    rect(0,0,1,1,bg)
    rect(0,0,1,.145,"#BCC9D2")
    rect(0,0,1,.068,"#D8E2EA")
    rect(0,.143,1,.006,"#889CAB")
    text(.04,.102,.071,sub and labels[row] or "设置",fg)
    text(.835,.10,.055,cursor.." / "..count,"#344B5B")
    rect(.57,.15,.004,.75,"#ACBAC6")
    text(.598,.715,.052,labels[row],fg)
    local detail=sub and optionLabel(row,cursor) or valueLabel(row,s[39])
    text(.598,.816,.051,detail=="›" and "按中心键" or detail,accent)
    for i=first,min(first+4,count) do
        local y=.15+(i-first)*.15
        local selected=i==cursor
        local c=selected and "#FFFFFF" or fg
        if selected then rect(0,y,.554,.15,accent) end
        if sub then
            text(.026,y+.099,.059,optionLabel(row,i),c)
            if row==3 or row==4 then
                rect(.314,y+.031,.073,.087,c)
                rect(.32,y+.04,.061,.069,choices[row][i])
            end
            if row~=9 and choices[row][i]==settings.get(keys[row]) then text(.41,y+.099,.05,"当前",c) end
        else
            text(.026,y+.099,.056,labels[i],c)
            text(.496,y+.097,.055,"›",c)
        end
    end
    if count>5 then
        rect(.554,.15,.017,.75,"#CCD5DA")
        rect(.554,.15+(first-1)*.75/count,.017,3.75/count,"#506B7B")
    end
    text(.05,.972,.047,sub and "中心键确认     MENU 取消" or "转动选择     中心键设置     MENU 返回","#415666")
    emit("memory","prefs:"..row)
end
local function showSettings(s,row)
    prefs={row=row or 1}
    drawSettings(s)
end
local function editSettings(s,key,delta,idle)
    local p=prefs
    if key=="timer" and p.sync then
        p.sync=nil
        drawSettings(s)
        emit("timer",idle)
        return
    end
    if key=="nav:menu" and p.choice then
        p.choice=nil
    elseif key=="nav:menu" or key=="nav:home" or key=="nav:playing" or key=="timer" then
        prefs=nil
        emit("memory","")
        emit("clear")
        if key=="nav:menu" then emit("back")
        elseif key=="nav:home" then emit("reset","main")
        else emit("reset") end
        emit("timer",key=="nav:menu" and idle or 0)
        return
    elseif delta~=0 then
        if p.choice then p.choice=clamp(p.choice+delta,1,#choices[p.row])
        else p.row=clamp(p.row+delta,1,#labels) end
    else
        if key:sub(1,4)=="tap:" then
            local point=string.split(key,":")
            local y=tonumber(point[3])
            if (tonumber(point[2]) or 1)>.57 or not y or y<.15 or y>=.90 then return end
            local index=p.first+floor((y-.15)/.15)
            if p.choice then
                if index>#choices[p.row] then return end
                p.choice=index
            else p.row=index end
        elseif key~="nav:select" then return end
        local row=p.row
        if p.choice then
            if row==9 then
                if p.choice==2 then
                    for _,name in ipairs(keys) do settings.reset(name) end
                    p.sync=true
                end
            else
                settings.set(keys[row],choices[row][p.choice])
                p.sync=true
            end
            p.choice=nil
        elseif row==1 then
            settings.set("resume",not settings.get("resume"))
            p.sync=true
        elseif row==6 then
            emit("action","playMode")
            p.sync=true
        elseif row==7 then
            emit("cursor",2)
            emit("row")
        elseif row==8 then
            prefs=nil
            emit("clear")
            emit("memory","")
            emit("push","about")
            emit("timer",idle)
            return
        else
            p.choice=row==9 and 1 or table.find(choices[row],settings.get(keys[row])) or 1
        end
    end
    drawSettings(s)
    emit("timer",p.sync and 100 or idle)
end

return function(raw)
    local s=string.split(raw,"\t")
    local key,page,mode=s[1],s[2],s[3]
    local delta=key=="nav:next" and 1 or key=="nav:previous" and -1 or 0
    local index,count,item=tonumber(s[4]),tonumber(s[5]),s[6]
    local idle,overlay,step=tonumber(s[12]),tonumber(s[13]),tonumber(s[14])
    if settings then
        idle=math.round((settings.get("idleSeconds") or 60)*1000)
        s[12]=tostring(idle)
    end
    if key=="open" then
        local scores=string.split(s[21],",")
        for i,id in ipairs(order) do records[id]=tonumber(scores[i]) or 0 end
        if #scores==1 then records.stars=tonumber(scores[1]) or 0 end
        if settings and page=="settings" then
            showSettings(s,tonumber(s[20]:match("^prefs:(%d+)$")))
            emit("timer",idle)
        elseif restore(s[20]) then draw(true) else emit("timer",page~="" and idle or 0) end
        return
    end
    if key=="track" then position=nil; return end
    if game then inGame(s,key,delta); return end
    if prefs then editSettings(s,key,delta,idle); return end
    if settings and page=="about" and key=="nav:menu" then
        emit("back")
        showSettings(s,8)
        emit("timer",idle)
        return
    end
    if mode~="seek" then position=nil end
    if key=="timer" or key=="nav:playing" then emit("reset"); return end
    emit("timer",idle)
    if key=="nav:home" then emit("reset","main")
    elseif key=="nav:menu" then
        if page=="games" and tonumber(s[9])==1 then emit("reset","main")
        elseif page~="" then emit("back")
        elseif mode~="playing" then emit("reset")
        else emit("reset","main") end
    elseif key=="nav:lyrics" then emit("mode","lyrics")
    elseif key=="nav:select" then
        if page=="" then
            emit("mode",mode=="playing" and "seek" or mode=="seek" and "lyrics" or "playing")
        elseif string.sub(item,1,6)=="event:" and games[string.sub(item,7)] then
            start(string.sub(item,7))
            if game=="quiz" then quizLoad() end
            draw(true)
        elseif item=="push:settings" and settings then
            emit("push","settings")
            showSettings(s)
        elseif string.sub(item,1,5)=="push:" then emit("push",string.sub(item,6))
        elseif item=="nav:home" then emit("reset","main")
        elseif item=="nav:playing" then emit("reset")
        else emit("row") end
    elseif delta~=0 then
        if page~="" then
            if count>0 then emit("cursor",clamp(index+delta,0,count-1)) end
        elseif mode=="seek" then
            position=clamp((position or tonumber(s[10]))+delta*step*1000,0,tonumber(s[11]))
            emit("seek",position)
        else
            emit("mode","volume")
            emit("action",delta>0 and "volume:up" or "volume:down")
            emit("timer",overlay)
        end
    end
end
