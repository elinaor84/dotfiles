package main

import (
	"fmt"
	"math"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"time"
)

// store keeps what all sidebars share, as small files in one folder.
type store string

func openStore() (store, error) {
	base := os.Getenv("XDG_STATE_HOME")
	if base == "" {
		home, err := os.UserHomeDir()
		if err != nil {
			return "", err
		}
		base = filepath.Join(home, ".local/state")
	}
	dir := filepath.Join(base, "rex-sidebar")
	return store(dir), os.MkdirAll(filepath.Join(dir, "seen"), 0o700)
}

func (s store) read(name string) string {
	data, _ := os.ReadFile(filepath.Join(string(s), name))
	return strings.TrimSpace(string(data))
}

func (s store) write(name, value string) error {
	return os.WriteFile(filepath.Join(string(s), name), []byte(value), 0o600)
}

func (s store) remove(name string) { _ = os.RemoveAll(filepath.Join(string(s), name)) }

const defaultWidth = 34

func (s store) width() int {
	if width, err := strconv.Atoi(s.read("width")); err == nil && width >= 16 && width <= 80 {
		return width
	}
	return defaultWidth
}

// noteSwitch tells the other sidebars that you're about to see one of them because of a click here.
func (s store) noteSwitch() { _ = s.write("switched", strconv.FormatInt(time.Now().UnixMilli(), 10)) }

func (s store) lastSwitch() time.Time {
	at, _ := strconv.ParseInt(s.read("switched"), 10, 64)
	return time.UnixMilli(at)
}

// Shape is what a sidebar of the right width looks like in the Rex window as it is now. New and hidden tabs start
// with it, so that they don't change when you open them.
type Shape struct {
	Share         float64
	Columns, Rows int
}

func (s store) shape() (shape Shape, known bool) {
	n, _ := fmt.Sscan(s.read("shape"), &shape.Share, &shape.Columns, &shape.Rows)
	return shape, n == 3 && shape.Share > 0.03 && shape.Share <= 0.5 && shape.Columns > 0 && shape.Rows > 0
}

func (s store) saveShape(shape Shape) {
	if old, _ := s.shape(); math.Abs(old.Share-shape.Share) > 0.0005 || old.Columns != shape.Columns || old.Rows != shape.Rows {
		_ = s.write("shape", fmt.Sprintf("%.4f %d %d", shape.Share, shape.Columns, shape.Rows))
	}
}

// background is the last color a sidebar in view got, for the ones that Rex hasn't told theirs yet.
func (s store) background() (color [3]int, known bool) {
	n, _ := fmt.Sscan(s.read("background"), &color[0], &color[1], &color[2])
	return color, n == 3
}

func (s store) saveBackground(color [3]int) {
	if old, known := s.background(); !known || old != color {
		_ = s.write("background", fmt.Sprintln(color[0], color[1], color[2]))
	}
}

func seenName(block string) string {
	return "seen/" + strings.ReplaceAll(filepath.Base(block), ":", "-")
}

func (s store) seen(block string, program Program) bool {
	return program.Updated != "" && s.read(seenName(block)) == program.Updated
}

func pinName(session string) string { return "pinned/" + strings.ReplaceAll(session, ":", "-") }

// pin keeps a space from going away. It starts again in folder.
func (s store) pin(session, folder string) error {
	if err := os.MkdirAll(filepath.Join(string(s), "pinned"), 0o700); err != nil {
		return err
	}
	return s.write(pinName(session), folder)
}

func (s store) unpin(session string) { s.remove(pinName(session)) }

func (s store) pinned(session string) (folder string, is bool) {
	data, err := os.ReadFile(filepath.Join(string(s), pinName(session)))
	return string(data), err == nil
}

func (s store) hasPins() bool {
	pins, _ := os.ReadDir(filepath.Join(string(s), "pinned"))
	return len(pins) > 0
}

// lock makes this process the only watcher, until it ends or closes the file. It returns nil if there is another one.
func (s store) lock() *os.File {
	file, err := os.OpenFile(filepath.Join(string(s), "lock"), os.O_CREATE|os.O_RDWR, 0o600)
	if err != nil {
		return nil
	}
	if syscall.Flock(int(file.Fd()), syscall.LOCK_EX|syscall.LOCK_NB) != nil {
		file.Close()
		return nil
	}
	return file
}
