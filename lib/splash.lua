-- the opening: notes come down to a tape and its head writes them on it;
-- then a thread runs up from one stretch of the tape after another, out of
-- order, and the pieces climb it and are sewn into the title, letter by
-- letter. Silent; any key skips it.

local Title = include("lib/title")

local S = {}

S.DUR = 3.3
local WORD = "cockatoo"
local SC = 2
local TY = 8                    -- the title's ascender line
local TX0, TX1 = 10, 117        -- the tape, across
local TAPE = 47                 -- its bars stand on this line
local HEAR0, HEAR1 = 0.15, 0.95 -- the head writes the tape
local NOTES, NLIFE = 9, 0.45
local SEW0, SEW_LETTER = 1.0, 0.14
local SPREAD, FLY = 0.22, 0.3   -- a letter's pieces leave over SPREAD, each climbs for FLY
local SUB0 = 2.4

local function ease(x) x = util.clamp(x, 0, 1); return 1 - (1 - x) ^ 3 end
local function lv(x) return util.clamp(math.floor(x + 0.5), 0, 15) end

-- the same scatter every time
local function hash(i, k)
  local h = math.sin(i * 12.9898 + k * 78.233) * 43758.5453
  return h - math.floor(h)
end

local function head_x(t)
  return TX0 + (TX1 - TX0) * util.clamp((t - HEAR0) / (HEAR1 - HEAR0), 0, 1)
end

-- a point on the thread's curve
local function bez(a, b, c, s) return (1 - s) ^ 2 * a + 2 * (1 - s) * s * b + s * s * c end

local cells, x0, bars, words, letters, notes
local function layout()
  if cells then return end
  cells = Title.cell_list(WORD, SC)
  x0 = math.floor(64 - Title.cells(WORD) * SC / 2)
  -- the tape: words of sound between silences, a bar a column
  bars, words = {}, {}
  local x, n = TX0, 0
  while true do
    n = n + 1
    local len = 6 + math.floor(hash(n, 1) * 8)
    if x + len - 1 > TX1 then break end
    words[n] = { x0 = x, x1 = x + len - 1 }
    for c = x, x + len - 1 do
      local s = math.sin(math.pi * (c - x + 0.5) / len)
      bars[c] = { h = util.clamp(math.floor((0.4 + 0.6 * hash(c, 2)) * s * 5 + 1), 1, 5), w = n }
    end
    x = x + len + 2 + math.floor(hash(n, 3) * 3)
  end
  -- three words a lesson, the newest the brightest, as on the tape
  local nl = math.ceil(#words / 3)
  for k, w in ipairs(words) do
    w.l = (nl > 1) and (4 + 7 * ((k - 1) // 3) / (nl - 1)) or 11
  end
  -- each letter is said from a stretch of the tape, never twice running
  local offs = Title.offsets(WORD, SC)
  local total = Title.cells(WORD) * SC
  letters = {}
  local prev
  for i = 1, #offs do
    local k = math.floor(hash(i, 4) * #words) + 1
    if k == prev then k = k % #words + 1 end
    prev = k
    local w = words[k]
    local wd = (i < #offs) and (offs[i + 1] - offs[i] - SC) or (total - offs[i])
    local cx = x0 + offs[i] + wd / 2
    letters[i] = { w = w, t = SEW0 + (i - 1) * SEW_LETTER, x = offs[i], wd = wd, cx = cx,
                   px = ((w.x0 + w.x1) / 2 + cx) / 2 + (hash(i, 5) - 0.5) * 24, py = TAPE - 8 }
  end
  -- a letter's pieces leave from left to right as the thread runs along
  for n2, c in ipairs(cells) do
    local L = letters[c[3]]
    local r = util.clamp((c[1] - L.x) / math.max(1, L.wd - SC), 0, 1)
    c.L = L
    c.t = L.t + r * SPREAD + hash(n2, 6) * 0.03
    c.sx = math.floor(L.w.x0 + (L.w.x1 - L.w.x0) * r + 0.5)
    c.sy = TAPE - bars[c.sx].h + 1
  end
  -- what it hears: each note reaches the head as it goes by
  notes = {}
  for k = 1, NOTES do
    local ta = HEAR0 + 0.12 + (k - 1) / (NOTES - 1) * (HEAR1 - HEAR0 - 0.15)
    local tx = head_x(ta)
    notes[k] = { ta = ta, tx = tx, sx = tx - 12 - hash(k, 7) * 20, sy = 4 + hash(k, 8) * 18,
                 wob = hash(k, 9) * 6 }
  end
end

function S.draw(t)
  layout()
  screen.clear()
  screen.aa(0)
  local fade = 1
  if t > S.DUR - 0.4 then fade = util.clamp((S.DUR - t) / 0.4, 0, 1) end
  local calm = 1 - 0.5 * util.clamp((t - SUB0) / 0.5, 0, 1)
  local hx = head_x(t)
  -- the stretches being followed now
  local lit = {}
  for _, L in ipairs(letters) do
    local a = t - L.t
    if a >= 0 and a <= SPREAD + 0.05 then lit[L.w] = true end
  end
  -- the tape, written as the head goes by
  for x = TX0, TX1 do
    local b = bars[x]
    if b and x < hx then
      local w = words[b.w]
      screen.level(lv((lit[w] and 15 or w.l * calm) * fade))
      screen.rect(x, TAPE - b.h + 1, 1, b.h)
      screen.fill()
    end
  end
  -- the head: blinking while it writes, as in a lesson, then at rest
  screen.level(lv(((t < HEAR1 + 0.1) and ((math.floor(t * 6) % 2 == 0) and 15 or 6) or 2) * fade))
  screen.rect(math.floor(hx), TAPE - 6, 1, 7)
  screen.fill()
  -- what it hears, coming down to the head
  for _, nt in ipairs(notes) do
    local s = (t - (nt.ta - NLIFE)) / NLIFE
    if s >= 0 and s < 1 then
      local x = nt.sx + (nt.tx - nt.sx) * s
      local y = nt.sy + (TAPE - 7 - nt.sy) * s - 7 * math.sin(math.pi * s) + math.sin(s * 9 + nt.wob)
      local px, py = math.floor(x), math.floor(y)
      screen.level(lv(13 * math.min(1, s * 4, t / 0.2) * (1 - s * 0.4) * fade))
      -- a little note: its head and its stem
      screen.rect(px, py, 2, 1)
      screen.rect(px + 1, py - 2, 1, 2)
      screen.fill()
    end
  end
  -- the place each letter is said from, and its thread up to the letter
  for _, L in ipairs(letters) do
    local a = t - L.t
    if a >= 0 and a < SPREAD + 0.2 then
      local cx = math.floor(L.w.x0 + (L.w.x1 - L.w.x0) * util.clamp(a / SPREAD, 0, 1) + 0.5)
      if a <= SPREAD + 0.05 then
        screen.level(lv(15 * fade))
        screen.rect(cx, TAPE - 6, 1, 7)
        screen.fill()
      end
      screen.level(lv(8 * util.clamp((SPREAD + 0.2 - a) / 0.2, 0, 1) * fade))
      local x2, y2 = L.cx, TY + 7 * SC
      for k = 0, 40, 2 do
        local s = k / 40
        screen.pixel(math.floor(bez(cx + 0.5, L.px, x2, s)), math.floor(bez(TAPE - 7, L.py, y2, s)))
      end
      screen.fill()
    end
  end
  -- the pieces climb the thread and are sewn into the title
  for _, c in ipairs(cells) do
    local u = (t - c.t) / FLY
    if u >= 1 then
      screen.level(lv(15 * fade))
      screen.rect(x0 + c[1], TY + c[2], SC, SC)
      screen.fill()
    elseif u > 0 then
      local e = ease(u)
      local x = bez(c.sx, c.L.px, x0 + c[1], e)
      local y = bez(c.sy, c.L.py, TY + c[2], e)
      local sz = (e > 0.6) and SC or 1
      screen.level(lv((7 + 5 * e) * fade))
      screen.rect(math.floor(x + 0.5), math.floor(y + 0.5), sz, sz)
      screen.fill()
    end
  end
  -- the line under it
  if t > SUB0 then
    screen.font_face(1)
    screen.font_size(8)
    screen.level(lv(util.clamp((t - SUB0) / 0.35, 0, 1) * 9 * fade))
    screen.move(64, 62)
    screen.text_center("it sews back what it hears")
  end
end

return S
