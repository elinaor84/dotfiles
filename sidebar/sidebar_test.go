package main

import (
	"encoding/json"
	"regexp"
	"strings"
	"testing"

	"github.com/mattn/go-runewidth"
)

const viewJSON = `{"session_id":"s1","label":"~Store","active_window_id":"w2","windows":[
 {"window_id":"w1","label":"Cleanup","focused_block_id":"b1","layers":[{"layout":{"rect":[0,0,1,1],"block_id":"b1"},"blocks":[{"block_id":"b1","creator_name":"com.superlogical.terminal"},{"block_id":"m1","label":"droidstream","creator_name":"com.superlogical.terminal"}]}]},
 {"window_id":"w2","label":"Window 3bc0e834","focused_block_id":"b2","layers":[{"layout":{"rect":[0,0,1,1],"split":{"split_id":"x","ratio":0.2,
   "before":{"rect":[0,0,0.2,1],"block_id":"bar"},"after":{"rect":[0.2,0,0.8,1],"block_id":"b2"}}},
   "blocks":[{"block_id":"bar","label":"sidebar"},{"block_id":"b2","creator_name":"com.superlogical.terminal"}]}]}]}`

func model(t *testing.T) Model {
	t.Helper()
	var view View
	if err := json.Unmarshal([]byte(viewJSON), &view); err != nil {
		t.Fatal(err)
	}
	other := View{Session: Session{"s2", "~Backup"}, Active: "w3", Windows: []Window{{ID: "w3", Label: "שלום 日本 a very long tab name indeed", Layers: []Layer{{Blocks: []Block{{ID: "b3"}}}}}}}
	return Model{
		Order: []Session{{"s1", "~Store"}, {"s2", "~Backup"}},
		Views: map[string]View{"s1": view, "s2": other},
		Programs: map[string]Program{
			"b1": {Name: "codex", State: Done, Updated: "1"}, "b2": {Name: "claude", Title: "Fix the checkout", State: Done, Updated: "2"}, "b3": {Name: "claude", State: Blocked},
			"m1": {Name: "droidstream", Title: "Pixel_9:5554"},
		},
		Window: "w2",
		Seen:   func(string, Program) bool { return false },
		Pinned: func(session string) bool { return session == "s2" },
	}
}

var escape = regexp.MustCompile(`\x1b\[[0-9;?]*[A-Za-z]`)

func text(line Line) string { return strings.TrimRight(escape.ReplaceAllString(line.Text, ""), " ") }

func TestLooksLikeTheDesign(t *testing.T) {
	m := model(t)
	lines := m.lines(34, 24, 0)
	var got []string
	for _, line := range lines {
		got = append(got, text(line))
	}
	all := strings.Join(got, "\n")
	for _, want := range []string{" spaces\n\n ✓ ~Store                     pin\n ● ~Backup                 pinned\n", " new                     android\n ───", " agents                   grouped\n\n ✓ ~Store · Cleanup\n   codex  Pixel_9:5554\n ○ ~Store · Fix the checkout\n   claude\n ● ~Backup · "} {
		if !strings.Contains(all, want) {
			t.Errorf("missing %q in\n%s", want, all)
		}
	}
	if len(lines) != 24 || !strings.HasSuffix(all, "«") {
		t.Errorf("%d lines:\n%s", len(lines), all)
	}
}

func TestFitsEverySize(t *testing.T) {
	m := model(t)
	m.Notice = "To switch spaces from here, turn on Remote Control in Rex > Settings > General."
	for columns := 0; columns < 60; columns++ {
		for rows := 0; rows < 40; rows++ {
			lines := m.lines(columns, rows, rows)
			if rows > 14 && len(lines) != rows {
				t.Fatalf("%d lines for %d rows", len(lines), rows)
			}
			for _, line := range lines {
				if width := runewidth.StringWidth(text(line)); width > columns {
					t.Fatalf("%q is %d wide, not %d", text(line), width, columns)
				}
			}
		}
	}
}

func TestClicks(t *testing.T) {
	m := model(t)
	lines := m.lines(34, 24, 0)
	find := func(part string) (int, int) {
		for y, line := range lines {
			if x := strings.Index(text(line), part); x >= 0 {
				return runewidth.StringWidth(text(line)[:x]), y
			}
		}
		t.Fatalf("no %q", part)
		return 0, 0
	}
	for part, want := range map[string]Hit{
		"new": {Click: NewSpace}, "android": {Click: Android}, "grouped": {Click: Sort}, "«": {Click: Hide}, "spaces": {},
		"pin": {Click: Pin, Place: Place{Session: "s1"}}, "pinned": {Click: Go, Place: Place{Session: "s2"}}, "✓ ~Store ": {Click: Go, Place: Place{Session: "s1"}},
		"Cleanup": {Click: Go, Place: Place{"s1", "w1", "b1"}}, "codex": {Click: Go, Place: Place{"s1", "w1", "b1"}}, "● ~Backup": {Click: Go, Place: Place{Session: "s2"}},
	} {
		x, y := find(part)
		if hit := at(lines, x, y); hit.Click != want.Click || hit.Place != want.Place {
			t.Errorf("%s: got %+v", part, hit)
		}
	}
}

func TestSortsByState(t *testing.T) {
	m := model(t)
	m.ByState = true
	if agents := m.agents(); agents[0].Block != "b3" || agents[1].Block != "b1" || agents[2].Block != "b2" {
		t.Errorf("%+v", agents)
	}
}

func TestParsesInputInPieces(t *testing.T) {
	inputs, rest := parse([]byte("junk\x1b[<0;5;7M\x1b[<0;5;7m\x1b[<65;1;1M\x1b]11;rgb:1e1e/1e1e/2e2e\x1b\\\x1b[?997;1n\x1b[<35;3;4M\x1b[O\x1b[I\x1b[<0;1"))
	if len(inputs) != 6 || inputs[5] != (Input{Focused: true}) || inputs[4] != (Input{X: 2, Y: 3, Moved: true}) || inputs[0] != (Input{X: 4, Y: 6, Pressed: true}) || inputs[1].Wheel != 1 || *inputs[2].Background != [3]int{30, 30, 46} || !inputs[3].Recolored {
		t.Errorf("%+v", inputs)
	}
	if inputs, _ = parse(append(rest, "2;3M"...)); len(inputs) != 1 || inputs[0].X != 11 || inputs[0].Y != 2 {
		t.Errorf("%+v", inputs)
	}
}

func TestProgramNamesArePlain(t *testing.T) {
	for in, want := range map[string]string{"claude-code": "claude", "/usr/bin/Codex": "codex", "-zsh": "zsh", "x\x1b[31m": "x[31m"} {
		if got := programName("", in); got != want {
			t.Errorf("%q: %q", in, got)
		}
	}
	if got := plain("✳ Fix\x1b]0;x\x07 it\u202e"); got != "Fix]0;x it" {
		t.Errorf("%q", got)
	}
	if got := plain("~Store"); got != "~Store" {
		t.Errorf("%q", got)
	}
}

func TestFocusGoesOnAroundTheTab(t *testing.T) {
	panes := []Block{{ID: "a"}, {ID: "b"}, {ID: "c"}}
	for from, want := range map[string]string{"c": "a", "a": "c", "b": "b", "": "a", "gone": "a"} {
		if got := nextPane(panes, from); got != want {
			t.Errorf("%s: %s", from, got)
		}
	}
	if got := nextPane(panes[:1], "a"); got != "a" {
		t.Error(got)
	}
}
