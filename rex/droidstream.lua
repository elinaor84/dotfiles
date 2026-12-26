-- Puts the screen of an Android device next to the pane you are in, or takes it away again.
-- With several devices to choose from it asks which one. Those that another tab shows only count if there is no other.
-- An emulator that is off is started, without a window of its own, and goes off with its last mirror.

local M = {}

local name = "droidstream"
local program = os.getenv("HOME") .. "/.local/bin/droidstream"

local function check(result, problem)
  if not result then error(name .. ": " .. tostring(problem), 0) end
  return result
end

-- The mirrors in the tab that holds this block.
local function mirrors_beside(block_id)
  for _, tab in ipairs(check(rex.session.view{}).windows) do
    local mirrors, is_here = {}, false
    for _, layer in ipairs(tab.layers) do
      for _, block in ipairs(layer.blocks) do
        is_here = is_here or block.block_id == block_id
        if block.label == name then table.insert(mirrors, block.block_id) end
      end
    end
    if is_here then return mirrors end
  end
  return {}
end

-- Compiles the program first if it has to, which takes a while.
local function devices()
  local listing = check(rex.exec({ program, "--list" }, { timeout = 120 }))
  check(listing.ok, listing.stderr)
  local free, open = {}, {}
  for serial, title, state in listing.stdout:gmatch("([^\t\n]+)\t([^\t\n]*)\t([^\n]*)") do
    local item = { id = serial, title = title, subtitle = state == "off" and "Off. Starts it." or serial, detail = state }
    table.insert(state == "open" and open or free, item)
  end
  return #free > 0 and free or open
end

-- What the pane keeps of its width when a 20:9 phone of the same height stands next to it.
local function kept_width(block_id)
  local size = rex.block.call("com.superlogical.terminal", "size", { target = block_id })
  if not size or (size.columns or 0) < 1 then return 0.7 end
  local phone = size.rows * size.cell_height_px * 9 / 20
  local pane = size.columns * size.cell_width_px
  return 1 - math.max(0.1, math.min(phone / pane + 0.01, 0.5))
end

local function toggle(ctx)
  local mirrors = mirrors_beside(ctx.block_id)
  for _, id in ipairs(mirrors) do rex.block(id):close() end
  if #mirrors > 0 then return end

  local found = devices()
  local serial = found[1] and found[1].id
  local must_ask = #found > 1 or found[1] and found[1].detail == "off"
  if must_ask then serial = rex.ui.pick{ title = "Which Android device?", items = found } end
  -- Without a device the mirror opens too, and waits for one.
  if must_ask and not serial then return end

  check(rex.session.new_split{
    anchor_id = ctx.block_id,
    direction = "horizontal",
    side = "after",
    ratio = kept_width(ctx.block_id),
    focus = false,
    layout = rex.layout.block{
      flavor = "com.superlogical.terminal.shell",
      label = name,
      options = { command = { program, serial } },
    },
  })
end

function M.setup(key)
  rex.action{
    name = "droidstream_toggle",
    title = "Android Screen: Show or Hide",
    category = "Android",
    keywords = "mirror emulator phone device scrcpy",
    run = toggle,
  }
  if key then rex.bind(key, "droidstream_toggle") end
end

return M
