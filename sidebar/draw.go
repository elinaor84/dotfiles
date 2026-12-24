package main

import (
	"fmt"
	"slices"
	"strings"

	"github.com/mattn/go-runewidth"
)

// Model is what the sidebar shows.
type Model struct {
	Order    []Session
	Views    map[string]View
	Programs map[string]Program
	// Window is the one this sidebar is in.
	Window string
	// ByState lists the agents that need you first, rather than by space.
	ByState bool
	// Seen tells whether you looked at a pane since its agent was done.
	Seen func(block string, program Program) bool
	// Pinned tells whether a space stays when its last tab closes.
	Pinned func(session string) bool
	Notice string
}

type Agent struct {
	Place
	Space, Tab, Name string
	State            State
	// Device is the Android device that a mirror in the same tab shows.
	Device string
}

// Place is something to go to. A space has only a session.
type Place struct{ Session, Window, Block string }

type Click int

const (
	Nothing Click = iota
	Go
	NewSpace
	Android
	Pin
	Sort
	Hide
)

type Hit struct {
	From, To int
	Click    Click
	Place    Place
}

type Line struct {
	Text string
	On   bool
	Hits []Hit
}

func (m Model) state(block, window string, program Program) State {
	if program.State == Done && (window == m.Window || m.Seen(block, program)) {
		return Idle
	}
	return program.State
}

func (m Model) agents() []Agent {
	var agents []Agent
	for _, session := range m.Order {
		view := m.Views[session.ID]
		for _, window := range view.Windows {
			device := ""
			for _, pane := range window.panes() {
				if title := m.Programs[pane.ID].Title; pane.Label == mirror && title != mirror {
					device = title
				}
			}
			for _, pane := range window.panes() {
				if program := m.Programs[pane.ID]; program.isAgent() {
					agents = append(agents, Agent{
						Place{session.ID, window.ID, pane.ID},
						plain(view.Label), tabName(window, program), program.Name, m.state(pane.ID, window.ID, program), device,
					})
				}
			}
		}
	}
	if m.ByState {
		slices.SortStableFunc(agents, func(a, b Agent) int { return int(b.State - a.State) })
	}
	return agents
}

const (
	dim    = "\x1b[2m"
	bold   = "\x1b[1m"
	green  = "\x1b[32m"
	red    = "\x1b[31m"
	yellow = "\x1b[33m"
	button = "\x1b[32;7m"
	reset  = "\x1b[22;27;39m"
)

var marks = map[State]string{Idle: green + "○", Done: green + "✓", Working: yellow + "◐", Failed: red + "✗", Blocked: red + "●"}

// row fits left and right into width, and cuts left when both don't. Neither may hold escape sequences.
func row(width int, style, left, rightStyle, right string) string {
	room := max(0, width-runewidth.StringWidth(right))
	if right != "" {
		room = max(0, room-1)
	}
	left = runewidth.Truncate(left, room, "…")
	gap := max(0, width-runewidth.StringWidth(left)-runewidth.StringWidth(right))
	return style + left + reset + strings.Repeat(" ", gap) + rightStyle + right + reset
}

// lines draws the sidebar: the spaces above, the agents below, scrolled down by scroll agents.
func (m Model) lines(columns, rows, scroll int) []Line {
	width := columns - 2
	if width < 8 || rows < 8 {
		return make([]Line, max(0, rows))
	}
	blank := Line{}
	plainLine := func(text string) Line { return Line{Text: " " + text} }
	agents := m.agents()

	here := ""
	for id, view := range m.Views {
		if slices.ContainsFunc(view.Windows, func(w Window) bool { return w.ID == m.Window }) {
			here = id
		}
	}

	spaces := []Line{plainLine(row(width, dim, "spaces", "", "")), blank}
	for _, session := range m.Order {
		state := Idle
		for _, agent := range agents {
			if agent.Session == session.ID {
				state = max(state, agent.State)
			}
		}
		line := Line{On: session.ID == here, Hits: []Hit{{0, columns, Go, Place{Session: session.ID}}}}
		pin := ""
		if m.Pinned(session.ID) {
			pin = "pinned"
		} else if line.On {
			pin = "pin"
		}
		if line.On {
			// Only here, so that a click on another space always goes there.
			line.Hits = slices.Insert(line.Hits, 0, Hit{columns - 2 - len(pin), columns, Pin, Place{Session: session.ID}})
		}
		line.Text = " " + marks[state] + reset + " " + row(width-2, bold, plain(m.Views[session.ID].Label), dim, pin)
		spaces = append(spaces, line)
	}

	const android = " android "
	middle := []Line{
		{Text: " " + row(width, dim, "new", button, android), Hits: []Hit{{0, 5, NewSpace, Place{}}, {columns - 1 - len(android), columns, Android, Place{}}}},
		plainLine(dim + strings.Repeat("─", width) + reset),
	}
	order := "grouped"
	if m.ByState {
		order = "by status"
	}
	middle = append(middle, Line{Text: " " + row(width, dim, "agents", dim, order), Hits: []Hit{{columns - 2 - len(order), columns, Sort, Place{}}}}, blank)

	bottom := []Line{}
	for _, part := range wrap(m.Notice, width) {
		bottom = append(bottom, plainLine(yellow+part+reset))
	}
	bottom = append(bottom, Line{Text: " " + row(width, "", "", dim, "«"), Hits: []Hit{{columns - 4, columns, Hide, Place{}}}})

	// Each half gets half the height, unless the agents need more and the spaces less.
	room := rows - len(middle) - len(bottom)
	if room < 4 {
		return make([]Line, rows)
	}
	upper := room / 2
	if need := 2 * len(agents); need > room-upper {
		upper = max(min(len(spaces), upper), room-need)
	}
	for len(spaces) < upper {
		spaces = append(spaces, blank)
	}
	lines := append(spaces[:upper:upper], middle...)

	left := (room - upper) / 2
	scroll = max(0, min(scroll, len(agents)-left))
	for _, agent := range agents[scroll:] {
		if left == 0 {
			break
		}
		left--
		hits := []Hit{{0, columns, Go, agent.Place}}
		on := agent.Window == m.Window
		name := runewidth.Truncate(agent.Space, width-2, "…")
		rest := ""
		if space := width - 2 - runewidth.StringWidth(name); space > 4 {
			rest = row(space, dim, " · "+agent.Tab, "", "")
		}
		program := row(width-2, dim, agent.Name, "", "")
		if room := width - 5 - runewidth.StringWidth(agent.Name); agent.Device != "" && room > 4 {
			tag := " " + runewidth.Truncate(agent.Device, room, "…") + " "
			program = dim + agent.Name + reset + " " + button + tag + reset
		}
		lines = append(lines,
			Line{Text: " " + marks[agent.State] + reset + " " + bold + name + reset + rest, On: on, Hits: hits},
			Line{Text: "   " + program, On: on, Hits: hits})
	}
	for len(lines) < rows-len(bottom) {
		lines = append(lines, blank)
	}
	return append(lines, bottom...)
}

func wrap(text string, width int) []string {
	var lines []string
	for _, word := range strings.Fields(text) {
		word = runewidth.Truncate(word, width, "…")
		if last := len(lines) - 1; last >= 0 && runewidth.StringWidth(lines[last]+" "+word) <= width {
			lines[last] += " " + word
		} else {
			lines = append(lines, word)
		}
	}
	return lines
}

func at(lines []Line, x, y int) Hit {
	if y >= 0 && y < len(lines) {
		for _, hit := range lines[y].Hits {
			if x >= hit.From && x < hit.To {
				return hit
			}
		}
	}
	return Hit{}
}

// frame is what to print to show lines. highlight colors the background of the current space and agent.
func frame(lines []Line, columns int, highlight string) string {
	var out strings.Builder
	out.WriteString("\x1b[?2026h")
	for i, line := range lines {
		fmt.Fprintf(&out, "\x1b[%d;1H\x1b[0m", i+1)
		if line.On {
			out.WriteString(highlight)
		}
		// Erasing first fills the line with the background it was given.
		out.WriteString("\x1b[2K" + line.Text)
	}
	out.WriteString("\x1b[0m\x1b[?2026l")
	return out.String()
}
