-- 群星：歌名和歌手决定星座，同一首歌永远是同一个形状。脚本只在换歌时算一次，飞行和点亮由布局完成。
local N, STEM = 12, {3, 5, 8, 10}      -- 主星数；支星分别长在第几颗主星上
local CHORD = {{2, 5}, {7, 10}}        -- 可能闭合成斗形的两处
local LO, HI, FLY = .06, .94, 1500
local seed = 1

local function rnd()
    seed = seed * 48271 % 2147483647
    return seed / 2147483647
end
local function side(a, b, c) return (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x) end
local function crosses(a, b, c, d) return side(a, b, c) * side(a, b, d) < 0 and side(c, d, a) * side(c, d, b) < 0 end
local function apart(a, b)
    local x, y = a.x - b.x, a.y - b.y
    return math.sqrt(x * x + y * y)
end
-- 点到线段的距离，避免星星贴在别人的连线上
local function clear(p, a, b)
    local dx, dy = b.x - a.x, b.y - a.y
    local t = math.clamp(((p.x - a.x) * dx + (p.y - a.y) * dy) / (dx * dx + dy * dy), 0, 1)
    local x, y = p.x - a.x - dx * t, p.y - a.y - dy * t
    return math.sqrt(x * x + y * y)
end
local function fits(s, p, from, count)
    local room = 1
    for j = 1, count do
        if s[j] ~= from then
            room = math.min(room, apart(p, s[j]))
            if room <= .11 then return nil end
        end
    end
    for j = 2, count do
        local a, b = s[j - 1], s[j]
        if a == from or b == from then
            if clear(p, a, b) < .07 then return nil end
        elseif clear(p, a, b) < .075 or crosses(a, b, from, p) then return nil end
    end
    return room
end

local function walk()
    local s = {{x = .1 + rnd() * .25, y = .2 + rnd() * .6}}
    local way = (rnd() - .5) * 1.6
    for i = 2, N do
        local best, score, turn
        local a = s[i - 1]
        for try = 1, 30 do
            if best and try > 8 then break end
            -- 走进死角时放宽转角，不急着整条重来
            local bend = (.25 + rnd() * (try > 8 and 2.3 or 1.25)) * (rnd() < .5 and -1 or 1)
            local far = .13 + rnd() * rnd() * .24
            local p = {x = a.x + math.cos(way + bend) * far, y = a.y + math.sin(way + bend) * far}
            if p.x > LO and p.x < HI and p.y > LO and p.y < HI then
                local room = fits(s, p, a, i - 1)
                if room then
                    local v = math.min(room, .26) + rnd() * .16
                    if not best or v > score then best, score, turn = p, v, way + bend end
                end
            end
        end
        if not best then return nil end
        s[i], way = best, turn
    end
    return s
end

local function spread(s)
    local l, r, t, b = 1, 0, 1, 0
    for _, p in s do l, r, t, b = math.min(l, p.x), math.max(r, p.x), math.min(t, p.y), math.max(b, p.y) end
    local w, h = r - l, b - t
    local k = math.min((HI - LO) / w, (HI - LO) / h)
    local kx, ky = math.min((HI - LO) / w, k * 1.3), math.min((HI - LO) / h, k * 1.3)
    for _, p in s do p.x, p.y = .5 + (p.x - (l + r) / 2) * kx, .5 + (p.y - (t + b) / 2) * ky end
end

local function digest(name)
    local h = 7
    for i = 1, #name do h = (h * 131 + string.byte(name, i)) % 2147483647 end
    return math.max(h, 1)
end

local function shape(key)
    seed = key
    for _ = 1, 6 do rnd() end
    local s
    for _ = 1, 8 do s = walk(); if s then break end end
    if not s then
        s = {}
        for i = 1, N do s[i] = {x = .06 + .08 * (i - 1), y = .5 + (rnd() - .5) * .5} end
    end
    spread(s)
    local twigs = {}
    for i, at in STEM do
        local a, best, wide = s[at], nil, 0
        for _ = 1, 7 do
            local way, far = rnd() * 6.283, .1 + rnd() * .1
            local p = {x = a.x + math.cos(way) * far, y = a.y + math.sin(way) * far}
            local room = p.x > .03 and p.x < .97 and p.y > .03 and p.y < .97 and fits(s, p, a, N)
            if room then for j = 1, i - 1 do room = math.min(room, apart(p, twigs[j])) end end
            if room and room > math.max(wide, .1) then best, wide = p, room end
        end
        -- 长不出来就和主星重合，看上去只是更亮
        twigs[i] = best and rnd() < .8 and best or {x = a.x, y = a.y}
    end
    local chords = {}
    for i, c in CHORD do
        local a, b = s[c[1]], s[c[2]]
        local ok = apart(a, b) < .42
        for j = 2, N do
            if s[j] ~= a and s[j] ~= b and s[j - 1] ~= a and s[j - 1] ~= b and crosses(a, b, s[j - 1], s[j]) then ok = false end
        end
        for j = 1, N do if s[j] ~= a and s[j] ~= b and clear(s[j], a, b) < .06 then ok = false end end
        chords[i] = ok and 1 or 0
    end
    local run, sum = {0}, 0
    for i = 2, N do sum += apart(s[i], s[i - 1]); run[i] = sum end
    for i = 1, N do run[i] /= sum end
    for _, p in twigs do table.insert(s, p) end
    return s, run, chords
end

local key, slot, spin, since = nil, 0, 0, -FLY
local bloomed = false

return function(e)
    if e.type == "animationEnd:bloom" then
        -- 只有真正浮现完才算数；没等到脚本时先走完的那次不算
        if key then bloomed = true; e.setVariable("done", 1) end
        return
    end
    -- 打开、换歌、飞完，以及转屏换布局（由 ping 时间轴通知）时更新
    local fresh = e.type == "open" or e.type == "animationEnd:ping" or e.type == "animationEnd:fly"
    if not fresh and e.type ~= "track" then return end
    if e.type == "open" then
        -- 菜单、队列关上或切回前台后脚本会重启，从记忆里接上原来的星座
        local a, b, c, d = string.match(e.memory, "^(%d+) (%d) (%d+) (%d)$")
        if a then key, slot, spin, bloomed = tonumber(a), tonumber(b), tonumber(c), d == "1" end
    end
    local now = digest(e.player.title .. "|" .. e.player.artist)
    if now == key and not fresh then return end
    local fly = key ~= nil and now ~= key
    local s, run, chords = shape(now)
    local function put(which)
        -- 横坐标占整数部分，纵坐标占小数部分，一个变量存一颗星
        for i, p in s do e.setVariable(which .. i, string.format("%.4f", math.floor(p.x * 1000 + .5) + math.clamp(p.y, 0, .999))) end
        e.setVariable(which .. "r", spin)
    end
    if fly then
        -- 上一次还没飞到一半就又切歌：继续朝原方向飞，只换目的地
        if e.timestamp - since > FLY / 2 then slot = 1 - slot; since = e.timestamp end
        spin += 24
        put(slot == 1 and "b" or "a")
        e.setVariable("dir", slot == 1 and 1 or -1)
    else
        -- 飞完就把两组写成一样，之后转屏、换布局时飞行进度从头算也看不出来
        slot, since = 0, -FLY
        put("a"); put("b")
        e.setVariable("dir", 0)
        e.setVariable("at", string.format("%.6f", (e.timestamp % 900 + 1) / 1e6))
    end
    key = now
    for i = 2, N - 1 do e.setVariable("f" .. i, string.format("%.4f", run[i])) end
    e.setVariable("c1", chords[1]); e.setVariable("c2", chords[2])
    -- 形状就绪，从这里开始浮现；数值不变时宿主不会重播
    e.setVariable("on", 1); e.setVariable("mark", .75)
    if bloomed then e.setVariable("done", 1) end
    emit("memory", string.format("%d %d %d %d", key, slot, spin, bloomed and 1 or 0))
end
