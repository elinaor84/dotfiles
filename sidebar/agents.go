package main

import (
	"path"
	"regexp"
	"slices"
	"strings"
	"unicode"
)

type State int

// From the least to the most pressing.
const (
	Idle State = iota
	Done
	Working
	Failed
	Blocked
)

var states = map[string]State{"done": Done, "working": Working, "error": Failed, "blocked": Blocked}

// Program is what runs in a pane.
type Program struct {
	Name    string
	Title   string
	State   State
	Updated string
}

var agentNames = []string{"claude", "codex", "gemini", "opencode", "amp", "copilot", "cursor-agent", "pi", "droid"}

func (p Program) isAgent() bool { return slices.Contains(agentNames, p.Name) }

// program asks Rex what runs in a pane. A shell in front isn't an agent, whatever ran there before it.
func (r *Rex) program(session, block string) (Program, error) {
	var process struct {
		Foreground struct{ Name, Argv0, Script string }
	}
	if err := r.onBlock("process", session, block, &process); err != nil {
		return Program{}, err
	}
	var title struct{ Title string }
	var status struct {
		Records []struct {
			State   string
			App     string `json:"effective_app"`
			Updated string `json:"updated_at"`
		}
	}
	// Both are extras: a pane without them is still a pane.
	_ = r.onBlock("title", session, block, &title)
	_ = r.onBlock("program_status", session, block, &status)

	front := process.Foreground
	program := Program{Name: programName(front.Script, front.Argv0, front.Name), Title: plain(title.Title)}
	if isShell(program.Name) {
		return program, nil
	}
	for _, record := range status.Records {
		if name := programName(record.App); name != "" && !program.isAgent() {
			program.Name = name
		}
		if state := states[record.State]; state >= program.State {
			program.State, program.Updated = state, record.Updated
		}
	}
	return program, nil
}

func isShell(name string) bool {
	return slices.Contains([]string{"", "zsh", "bash", "fish", "sh", "login", "nu"}, name)
}

// programName is the first name given, without its folder and endings such as -code.
func programName(names ...string) string {
	for _, name := range names {
		if name != "" {
			name = strings.ToLower(path.Base(strings.TrimPrefix(name, "-")))
			return plain(strings.TrimSuffix(strings.TrimSuffix(name, "-code"), "-cli"))
		}
	}
	return ""
}

// plain drops what a program could use to draw outside its line, and the spinner some put before their title.
func plain(text string) string {
	text = strings.Map(func(r rune) rune {
		if unicode.IsControl(r) || unicode.Is(unicode.Cf, r) {
			return -1
		}
		return r
	}, text)
	return strings.TrimSpace(strings.TrimLeftFunc(text, func(r rune) bool { return unicode.IsSymbol(r) && r != '~' || unicode.IsSpace(r) }))
}

var madeUp = regexp.MustCompile(`^Window [0-9a-f]{8}$`)

// tabName is the name a person gave the tab, else what runs in it.
func tabName(window Window, program Program) string {
	if name := plain(window.Label); name != "" && !madeUp.MatchString(name) {
		return name
	}
	if program.Title != "" {
		return program.Title
	}
	return program.Name
}
