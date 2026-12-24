// rex-sidebar shows spaces (Rex sessions) and agents in a pane on the left of every tab.
//
//	rex-sidebar          draws the sidebar; Rex runs it in each sidebar pane
//	rex-sidebar toggle   shows or hides the sidebar in all tabs
//	rex-sidebar watch    adds it to new tabs and keeps pinned spaces; the other two start this in the background
package main

import (
	"cmp"
	"context"
	"errors"
	"fmt"
	"math"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"time"

	"golang.org/x/term"
)

func main() {
	run := func() error { return errors.New("usage: rex-sidebar toggle") }
	switch strings.Join(os.Args[1:], " ") {
	case "":
		run = runPane
	case "toggle":
		run = toggle
	case "watch":
		run = watch
	}
	if err := run(); err != nil {
		fmt.Fprintln(os.Stderr, "rex-sidebar:", err)
		os.Exit(1)
	}
}

func toggle() error {
	shared, err := openStore()
	if err != nil {
		return err
	}
	rex, err := connect(context.Background())
	if err != nil {
		return err
	}
	sessions, err := rex.sessions()
	if err != nil {
		return err
	}
	views := map[string]View{}
	shown := false
	for _, session := range sessions {
		view, err := rex.view(session.ID)
		if err != nil {
			continue
		}
		views[session.ID] = view
		for _, window := range view.Windows {
			shown = shown || window.sidebar() != nil
		}
	}
	if !shown {
		if err := shared.write("on", strconv.FormatInt(time.Now().UnixNano(), 36)); err != nil {
			return err
		}
		for _, view := range views {
			err = errors.Join(err, rex.addSidebars(view, shared))
		}
		return errors.Join(err, startWatcher(shared))
	}
	// First, so that no sidebar brings back another.
	shared.remove("on")
	shared.remove("seen")
	for id, view := range views {
		for _, window := range view.Windows {
			if bar := window.sidebar(); bar != nil {
				if e := rex.call("block.close", args{"session_id": id, "block_id": bar.ID}, nil); e != nil && !isGone(e) {
					err = e
				}
			}
		}
	}
	return err
}

type Pane struct {
	Model
	rex    *Rex
	shared store
	block  string
	// session is the one this pane is in, or empty before Rex placed it.
	session       string
	columns, rows int
	scroll        int
	lines         []Line
	shown         string
	title         string
	highlight     string

	visible bool
	// stale panes are read again once this sidebar can be seen.
	stale map[string]bool
	// from is the pane that had focus before the sidebar.
	from string
	// pointer is the character the mouse was last seen on in this pane, and onScreen where that was.
	pointer  Input
	onScreen screenPoint
	// clicked is when the last click was handled.
	clicked time.Time
	// to is the pane that has focus after that click.
	to string
	// total is how many columns the whole window had when this pane last got its width.
	total   float64
	notices chan string
}

// askBackground asks the terminal for its background color. Rex may not answer in a tab that nobody is looking at.
const askBackground = "\x1b]11;?\x1b\\"

var errAlone = errors.New("no other pane is left in this tab")

func runPane() error {
	block := os.Getenv("REX_BLOCK")
	if block == "" || !term.IsTerminal(int(os.Stdin.Fd())) {
		return errors.New("Rex runs this in a pane. To show the sidebar, use: rex-sidebar toggle")
	}
	shared, err := openStore()
	if err != nil {
		return err
	}
	// After a restart, Rex starts the sidebars again but not the watcher.
	if err := startWatcher(shared); err != nil {
		return err
	}
	before, err := term.MakeRaw(int(os.Stdin.Fd()))
	if err != nil {
		return err
	}
	defer term.Restore(int(os.Stdin.Fd()), before)
	// No cursor, no wrapping, what the mouse does, and word of color changes.
	fmt.Print("\x1b[?1049h\x1b[?25l\x1b[?7l\x1b[?1003h\x1b[?1006h\x1b[?1004h\x1b[?2031h\x1b]0;sidebar\x07" + askBackground)
	defer fmt.Print("\x1b[?2031l\x1b[?1004l\x1b[?1006l\x1b[?1003l\x1b[?7h\x1b[?25h\x1b[?1049l")

	inputs := make(chan Input, 16)
	go readInput(os.Stdin, inputs)
	resized := make(chan os.Signal, 1)
	signal.Notify(resized, syscall.SIGWINCH)

	for {
		pane := &Pane{block: block, shared: shared, notices: make(chan string, 4)}
		if background, known := shared.background(); known {
			pane.highlight = highlight(background)
		}
		if err := pane.run(inputs, resized); errors.Is(err, errAlone) {
			return nil
		}
		// Rex restarted or the connection broke.
		time.Sleep(time.Second)
	}
}

func (p *Pane) run(inputs <-chan Input, resized <-chan os.Signal) error {
	rex, err := connect(context.Background())
	if err != nil {
		return err
	}
	defer rex.socket.CloseNow()
	p.rex = rex
	p.Views, p.Programs, p.stale = map[string]View{}, map[string]Program{}, map[string]bool{}
	p.Model.Seen = p.shared.seen
	p.Model.Pinned = func(session string) bool { _, is := p.shared.pinned(session); return is }
	p.columns, p.rows, _ = term.GetSize(int(os.Stdout.Fd()))
	if err := p.refresh(Changes{Sessions: true}); err != nil {
		return err
	}

	// These wait a moment for more of the same to arrive.
	stopped := func() *time.Timer { t := time.NewTimer(time.Hour); t.Stop(); return t }
	changed, settled, focused, quiet := stopped(), time.NewTimer(300*time.Millisecond), stopped(), stopped()
	for {
		p.draw()
		if p.hasFocus() {
			focused.Reset(150 * time.Millisecond)
		}
		select {
		case <-rex.Closed:
			return errors.New("Rex closed the connection")
		case <-rex.Changed:
			changed.Reset(50 * time.Millisecond)
		case <-changed.C:
			had := p.hasFocus()
			if err := p.refresh(rex.takeChanges()); err != nil {
				return err
			}
			// Rex may give the sidebar focus once more after a click.
			if p.hasFocus() && !had && time.Since(p.clicked) < time.Second {
				p.leave()
			}
		case <-resized:
			p.columns, p.rows, _ = term.GetSize(int(os.Stdout.Fd()))
			settled.Reset(250 * time.Millisecond)
		case <-settled.C:
			p.fitWidth()
		case <-focused.C:
			if p.hasFocus() && time.Since(p.clicked) < time.Second {
				p.leave()
			} else if p.hasFocus() {
				p.focus(nextPane(p.window().panes(), p.from))
			}
		case p.Notice = <-p.notices:
			quiet.Reset(12 * time.Second)
		case <-quiet.C:
			p.Notice = ""
		case input := <-inputs:
			p.handle(input)
			if input.Moved {
				p.onScreen = mousePosition()
			}
		}
	}
}

// echo is how long Rex can go on telling a pane that it got focus, after a click or after you came to its tab.
const echo = 250 * time.Millisecond

// gotFocus works out why this pane has focus. Rex keeps the click that gives a pane focus to itself, so this is the
// only sign of one. After a shortcut, focus goes on to the next pane in a moment.
func (p *Pane) gotFocus() {
	if min(time.Since(p.clicked), time.Since(p.shared.lastSwitch())) < echo {
		if time.Since(p.clicked) < time.Second {
			p.focus(p.to)
		} else {
			p.focus(p.from)
		}
	} else if !isShortcutHeld() && mousePosition().isNear(p.onScreen) {
		p.handle(Input{X: p.pointer.X, Y: p.pointer.Y, Pressed: true})
		p.focus(p.to)
	}
}

func (p *Pane) window() *Window { return p.Views[p.session].window(p.block) }

func (p *Pane) hasFocus() bool {
	window := p.window()
	return p.visible && window != nil && window.Focused == p.block
}

// refresh reads what changed. It fails when the connection does, or when this sidebar is the last pane in its tab.
func (p *Pane) refresh(changes Changes) error {
	if changes.Sessions {
		sessions, err := p.rex.sessions()
		if err != nil {
			return err
		}
		p.Order = sessions
		views := map[string]View{}
		for _, session := range sessions {
			if view, known := p.Views[session.ID]; known {
				views[session.ID] = view
			} else {
				changes.view(session.ID)
			}
		}
		p.Views = views
	}
	for id := range changes.Views {
		view, err := p.rex.view(id)
		if isGone(err) {
			delete(p.Views, id)
			continue
		} else if err != nil {
			return err
		}
		p.Views[id] = view
	}

	where := map[string]string{}
	for id, view := range p.Views {
		if view.window(p.block) != nil {
			p.session = id
		}
		for _, window := range view.Windows {
			for _, pane := range window.panes() {
				if pane.Creator != terminal {
					continue
				}
				where[pane.ID] = id
				if _, known := p.Programs[pane.ID]; !known || changes.Blocks[pane.ID] {
					p.stale[pane.ID] = true
				}
			}
		}
	}
	for block := range p.Programs {
		if where[block] == "" {
			delete(p.Programs, block)
		}
	}

	window := p.window()
	if window == nil {
		if p.session != "" {
			return errAlone // Someone took it out of its tab.
		}
		return nil // Rex starts a pane before it has a place.
	}
	if folder, pinned := p.shared.pinned(p.session); pinned && len(window.panes()) == 0 && len(p.Views[p.session].Windows) == 1 {
		// The space ends with its last tab, so start this tab afresh.
		share := 0.2
		if shape, known := p.shared.shape(); known {
			share = shape.Share
		}
		return p.rex.call("session.new_split", args{
			"session_id": p.session, "anchor_id": p.block, "direction": "horizontal", "side": "after", "ratio": share, "layout": shell(folder),
		}, nil)
	}
	if len(window.panes()) == 0 {
		// Just ending isn't enough for a sidebar that Rex brought back after a restart: that runs in a shell.
		_ = p.rex.call("block.close", args{"session_id": p.session, "block_id": p.block}, nil)
		return errAlone
	}
	p.Window = window.ID
	if window.Focused != p.block {
		p.from = window.Focused
	}
	wasVisible := p.visible
	p.visible = p.Views[p.session].Active == window.ID
	if p.visible != wasVisible {
		// You came to this tab, or you were in it until now.
		defer p.look(*window)
	}
	if p.visible && !wasVisible {
		fmt.Print(askBackground)
	}
	if !p.visible {
		// The Rex window may have changed size since this tab was last shown.
		if shape, known := p.shared.shape(); known {
			if share := window.share(p.block); share != 0 && math.Abs(share-shape.Share) > 0.003 {
				_ = p.rex.setShare(p.session, *window, p.block, shape.Share)
			}
		}
		return nil
	}
	for block := range p.stale {
		delete(p.stale, block)
		if where[block] == "" {
			continue
		}
		program, err := p.rex.program(where[block], block)
		if err != nil && !isGone(err) {
			return err
		}
		p.Programs[block] = program
	}
	return nil
}

// look notes that you saw what is done in a window.
func (p *Pane) look(window Window) {
	for _, pane := range window.panes() {
		if program := p.Programs[pane.ID]; program.State == Done {
			_ = p.shared.write(seenName(pane.ID), program.Updated)
		}
	}
}

func (p *Pane) draw() {
	if !p.visible {
		return
	}
	// Rex names a tab after the pane with focus. That is the sidebar for a moment when you click it.
	if program := p.Programs[p.from]; program != (Program{}) {
		if title := cmp.Or(program.Title, program.Name); title != p.title {
			p.title = title
			fmt.Print("\x1b]0;" + title + "\x07")
		}
	}
	p.ByState = p.shared.read("sort") == "state"
	p.scroll = max(0, min(p.scroll, len(p.agents())-1))
	p.lines = p.Model.lines(p.columns, p.rows, p.scroll)
	if next := frame(p.lines, p.columns, p.highlight); next != p.shown {
		p.shown = next
		fmt.Print(next)
	}
}

func (p *Pane) handle(input Input) {
	switch {
	case input.Focused:
		p.gotFocus()
	case input.Recolored:
		fmt.Print(askBackground)
	case input.Background != nil:
		p.highlight = highlight(*input.Background)
		if p.visible && p.app() != "" {
			p.shared.saveBackground(*input.Background)
		}
	case input.Wheel != 0:
		p.scroll += input.Wheel
	case input.Moved:
		p.pointer = input
	case input.Pressed && time.Since(p.clicked) > echo:
		p.clicked, p.to = time.Now(), p.from
		hit := at(p.lines, input.X, input.Y)
		// This tab keeps its focus, and Rex shows the icon of the pane that has it.
		if hit.Click != Go || hit.Place.Window != p.Window {
			p.focus(p.from)
		}
		switch hit.Click {
		case Go:
			p.goTo(hit.Place)
		case NewSpace:
			p.ask("session.new", args{})
		case Android:
			go p.android(p.from, p.app())
		case Pin:
			p.togglePin()
		case Sort:
			order := "state"
			if p.ByState {
				order = "space"
			}
			_ = p.shared.write("sort", order)
		case Hide:
			// It closes this pane too.
			if err := startApart("toggle"); err != nil {
				p.tell(err.Error())
			}
		}
	}
}

// togglePin pins or unpins the space this sidebar is in.
func (p *Pane) togglePin() {
	if _, pinned := p.shared.pinned(p.session); pinned {
		p.shared.unpin(p.session)
		return
	}
	if err := p.shared.pin(p.session, p.rex.folder(p.session, p.from)); err != nil {
		p.tell(err.Error())
	}
}

func (p *Pane) focus(block string) {
	if block != "" {
		_ = p.rex.call("session.focus_block", args{"session_id": p.session, "block_id": block}, nil)
	}
}

// leave takes focus from the sidebar to where the last click went, by way of the pane that had it in this tab.
func (p *Pane) leave() {
	p.focus(p.from)
	if p.to != p.from {
		p.focus(p.to)
	}
}

func (p *Pane) goTo(place Place) {
	view := p.Views[place.Session]
	if place.Session != p.session || place.Block != "" {
		p.shared.noteSwitch()
	}
	if place.Block != "" {
		if place.Session == p.session {
			p.to = place.Block
		}
		if err := p.rex.call("session.focus_block", args{"session_id": place.Session, "block_id": place.Block}, nil); err != nil {
			p.tell(err.Error())
			return
		}
	} else {
		place.Window = view.Active
	}
	for _, window := range view.Windows {
		if window.ID == place.Window {
			p.look(window)
		}
	}
	if place.Session != p.session {
		where := args{"session_id": place.Session}
		if place.Block != "" {
			// Without it, Rex may open the tab it last showed there.
			where["window_id"] = place.Window
		}
		p.ask("session.select", where)
	} else if place.Block == "" {
		p.focus(p.from)
	} else if place.Window != p.Window && p.app() != "" {
		// Rex may still be giving focus to this pane because of the click, and would come back here for that.
		p.ask("session.select", args{"session_id": place.Session, "window_id": place.Window})
	}
}

// app is the Rex window that shows this sidebar.
func (p *Pane) app() string {
	if window := p.window(); window != nil && window.sidebar() != nil {
		return window.sidebar().Owner
	}
	return ""
}

// ask has the Rex app do something only it can do, which takes its Remote Control setting.
func (p *Pane) ask(action string, arguments args) {
	app := p.app()
	if app == "" {
		p.tell("Only the Rex app can do this.")
		return
	}
	p.shared.noteSwitch()
	go func() {
		err := p.rex.call("client.perform", args{"client_id": app, "action": action, "args": arguments}, nil)
		var refused *CallError
		if errors.As(err, &refused) && refused.Code == "refused" {
			p.tell("To switch spaces from here, turn on Remote Control in Rex > Settings > General.")
		} else if err != nil {
			p.tell(err.Error())
		}
	}()
}

// android opens or closes the Android mirror beside a pane, as its shortcut does.
func (p *Pane) android(block, app string) {
	command := exec.Command(filepath.Join(os.Getenv("REX_BIN_DIR"), "rex"), "do", "droidstream_toggle", "--block", block, "--timeout", "120s")
	command.Env = append(os.Environ(), "REX_CLIENT="+app)
	if out, err := command.CombinedOutput(); err != nil {
		lines := strings.Split(strings.TrimSpace(string(out)), "\n")
		p.tell(plain(strings.TrimPrefix(lines[len(lines)-1], "Error: ")))
	}
}

func (p *Pane) tell(notice string) {
	select {
	case p.notices <- notice:
	default:
	}
}

// fitWidth keeps the sidebar as wide as it was when the window changes size, and remembers the width you drag it to.
func (p *Pane) fitWidth() {
	window := p.window()
	if window == nil || p.app() == "" || p.columns < 1 {
		return
	}
	share := window.share(p.block)
	if share == 0 {
		return
	}
	width := p.shared.width()
	before := p.total
	p.total = float64(p.columns) / share
	if off := p.columns - width; off < -1 || off > 1 {
		if before == 0 || p.total < before*0.97 || p.total > before*1.03 {
			_ = p.rex.setShare(p.session, *window, p.block, ratio(width, p.columns, share))
			return
		}
		_ = p.shared.write("width", strconv.Itoa(p.columns))
	}
	if p.visible {
		p.shared.saveShape(Shape{share, p.columns, p.rows})
	}
}
