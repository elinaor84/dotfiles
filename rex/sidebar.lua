-- Spaces and agents in a pane on the left of every tab. install.sh builds the program from ../sidebar.

local M = {}

function M.setup(key)
  rex.action{
    name = "sidebar_toggle",
    title = "Sidebar: Toggle",
    category = "Sidebar",
    keywords = "spaces agents list show hide",
    run = function()
      local r, err = rex.exec({ os.getenv("REX_SIDEBAR") or os.getenv("HOME") .. "/.local/bin/rex-sidebar", "toggle" }, { timeout = 20 })
      if r == nil or not r.ok then error("sidebar: " .. tostring(err or r.stderr), 0) end
    end,
  }
  if key then rex.bind(key, "sidebar_toggle") end
  -- Brings the sidebars back when Rex restarts. Older versions of Rex don't know this.
  if rex.set then pcall(rex.set, "resume.trust.rex-sidebar", { command = { "rex-sidebar" }, detect = true }) end
end

return M
