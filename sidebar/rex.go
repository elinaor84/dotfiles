package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/coder/websocket"
	"github.com/coder/websocket/wsjson"
)

const terminal = "com.superlogical.terminal"

type Session struct {
	ID    string `json:"session_id"`
	Label string `json:"label"`
}

type View struct {
	Session
	Active  string   `json:"active_window_id"`
	Windows []Window `json:"windows"`
}

type Window struct {
	ID      string  `json:"window_id"`
	Label   string  `json:"label"`
	Focused string  `json:"focused_block_id"`
	Layers  []Layer `json:"layers"`
}

// Layer is a set of panes. The first one of a window is its split layout, the others float above it.
type Layer struct {
	Layout *Node   `json:"layout"`
	Blocks []Block `json:"blocks"`
}

type Node struct {
	Rect  [4]float64 `json:"rect"`
	Block string     `json:"block_id"`
	Split *struct {
		ID     string  `json:"split_id"`
		Ratio  float64 `json:"ratio"`
		Before *Node   `json:"before"`
		After  *Node   `json:"after"`
	} `json:"split"`
}

type Block struct {
	ID      string `json:"block_id"`
	Label   string `json:"label"`
	Creator string `json:"creator_name"`
	Owner   string `json:"owner"`
}

// CallError is Rex's own answer to a call it refused.
type CallError struct {
	Code    string `json:"code"`
	Message string `json:"message"`
}

func (e *CallError) Error() string { return e.Message }

// Changes says what to read again.
type Changes struct {
	Sessions bool
	Views    map[string]bool
	Blocks   map[string]bool
}

func (c *Changes) empty() bool { return !c.Sessions && len(c.Views) == 0 && len(c.Blocks) == 0 }

type reply struct {
	Payload json.RawMessage `json:"payload"`
	Error   *CallError      `json:"error"`
}

// Rex is a control connection. Events only mark what changed, so a slow reader never holds up the connection.
type Rex struct {
	socket  *websocket.Conn
	Changed chan struct{}
	Closed  chan struct{}

	mu      sync.Mutex
	last    int
	waiting map[string]chan reply
	changes Changes
}

func socketPath() (string, error) {
	if server := os.Getenv("REX_SERVER"); server != "" {
		u, err := url.Parse(server)
		if err != nil || u.Scheme != "unix" {
			return "", fmt.Errorf("can't use the Rex server at %q", server)
		}
		return u.Path, nil
	}
	home, err := os.UserHomeDir()
	return filepath.Join(home, "Library/Application Support/rex/server.sock"), err
}

func connect(ctx context.Context) (*Rex, error) {
	path, err := socketPath()
	if err != nil {
		return nil, err
	}
	dial := func(ctx context.Context, _, _ string) (net.Conn, error) {
		return (&net.Dialer{}).DialContext(ctx, "unix", path)
	}
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	socket, _, err := websocket.Dial(ctx, "ws://localhost/api/control", &websocket.DialOptions{
		HTTPClient:   &http.Client{Transport: &http.Transport{DialContext: dial}},
		Subprotocols: []string{"rex.control.v1"},
	})
	if err != nil {
		return nil, err
	}
	socket.SetReadLimit(16 << 20)
	hello := map[string]any{"type": "hello", "api_revision": 41, "client": map[string]string{"kind": "cli", "name": "rex-sidebar", "version": "1"}}
	var welcome struct{ Type, Protocol string }
	if err := errors.Join(wsjson.Write(ctx, socket, hello), wsjson.Read(ctx, socket, &welcome)); err != nil {
		socket.CloseNow()
		return nil, err
	}
	if welcome.Type != "welcome" || welcome.Protocol != "rex.control.v1" {
		socket.CloseNow()
		return nil, errors.New("this Rex server speaks another protocol")
	}
	rex := &Rex{socket: socket, Changed: make(chan struct{}, 1), Closed: make(chan struct{}), waiting: map[string]chan reply{}}
	go rex.read()
	return rex, nil
}

func (r *Rex) read() {
	defer close(r.Closed)
	for {
		var message struct {
			Type, ID string
			reply
		}
		if err := wsjson.Read(context.Background(), r.socket, &message); err != nil {
			return
		}
		switch message.Type {
		case "response":
			r.mu.Lock()
			answer := r.waiting[message.ID]
			delete(r.waiting, message.ID)
			r.mu.Unlock()
			if answer != nil {
				answer <- message.reply
			}
		case "event":
			r.mu.Lock()
			r.changes.note(message.Payload)
			some := !r.changes.empty()
			r.mu.Unlock()
			if some {
				select {
				case r.Changed <- struct{}{}:
				default:
				}
			}
		}
	}
}

type event struct {
	Type    string          `json:"type"`
	Payload json.RawMessage `json:"payload"`
}

func (c *Changes) note(raw json.RawMessage) {
	var outer event
	if json.Unmarshal(raw, &outer) != nil {
		return
	}
	switch outer.Type {
	case "session_created", "session_destroyed", "session_moved":
		c.Sessions = true
	case "session_event":
		var inner struct {
			Session string `json:"session_id"`
			Event   event  `json:"event"`
		}
		if json.Unmarshal(outer.Payload, &inner) != nil {
			return
		}
		if inner.Event.Type == "session_view_changed" {
			c.view(inner.Session)
			return
		}
		var block struct {
			ID   string `json:"block_id"`
			Name string `json:"name"`
		}
		if inner.Event.Type != "block_event" || json.Unmarshal(inner.Event.Payload, &block) != nil {
			return
		}
		switch block.Name {
		case "program_status_changed", "program_status_removed", "process_changed", "title_changed":
			c.block(block.ID)
		}
	}
}

func (c *Changes) view(id string) {
	if c.Views == nil {
		c.Views = map[string]bool{}
	}
	c.Views[id] = true
}

func (c *Changes) block(id string) {
	if c.Blocks == nil {
		c.Blocks = map[string]bool{}
	}
	c.Blocks[id] = true
}

func (r *Rex) takeChanges() Changes {
	r.mu.Lock()
	defer r.mu.Unlock()
	changes := r.changes
	r.changes = Changes{}
	return changes
}

type args map[string]any

// call runs a method and reads its result into result, unless that is nil.
func (r *Rex) call(method string, payload args, result any) error {
	answer := make(chan reply, 1)
	r.mu.Lock()
	r.last++
	id := strconv.Itoa(r.last)
	r.waiting[id] = answer
	r.mu.Unlock()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	request := map[string]any{"type": "request", "id": id, "method": method, "payload": payload}
	if err := wsjson.Write(ctx, r.socket, request); err != nil {
		return err
	}
	select {
	case got := <-answer:
		if got.Error != nil {
			return got.Error
		}
		if result == nil {
			return nil
		}
		return json.Unmarshal(got.Payload, result)
	case <-r.Closed:
		return errors.New("Rex closed the connection")
	case <-time.After(15 * time.Second):
		return errors.New("Rex didn't answer")
	}
}

func (r *Rex) onBlock(method, session, block string, result any) error {
	return r.call(terminal+"."+method, args{"session_id": session, "block_id": block, "args": args{}}, result)
}

func (r *Rex) sessions() ([]Session, error) {
	var all struct{ Sessions []Session }
	err := r.call("session.attach_all", args{"event_scope": "all"}, &all)
	return all.Sessions, err
}

func (r *Rex) view(session string) (View, error) {
	var view View
	err := r.call("session.view", args{"session_id": session}, &view)
	return view, err
}

// isGone tells a thing that closed in the meantime from a real failure.
func isGone(err error) bool {
	var refused *CallError
	return errors.As(err, &refused) && strings.HasSuffix(refused.Code, "not_found")
}
