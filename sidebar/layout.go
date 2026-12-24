package main

import (
	"math"
	"os"
	"path/filepath"
	"slices"
)

// label marks a pane as a sidebar, here and for other clients that want to leave it out.
const label = "sidebar"

// mirror marks a pane that shows an Android device. Its title is the name of the device.
const mirror = "droidstream"

func (w Window) sidebar() *Block {
	for _, layer := range w.Layers {
		for i, block := range layer.Blocks {
			if block.Label == label {
				return &layer.Blocks[i]
			}
		}
	}
	return nil
}

// panes lists the panes that aren't the sidebar, in layout order and with the floating ones last.
func (w Window) panes() []Block {
	var panes []Block
	for _, layer := range w.Layers {
		for _, block := range layer.Blocks {
			if block.Label != label {
				panes = append(panes, block)
			}
		}
	}
	return panes
}

func (w Window) root() *Node {
	if len(w.Layers) == 0 {
		return nil
	}
	return w.Layers[0].Layout
}

func (n *Node) find(block string) *Node {
	switch {
	case n == nil:
		return nil
	case n.Split == nil:
		if n.Block == block {
			return n
		}
		return nil
	}
	if found := n.Split.Before.find(block); found != nil {
		return found
	}
	return n.Split.After.find(block)
}

func (v View) window(block string) *Window {
	for i, window := range v.Windows {
		if slices.ContainsFunc(window.Layers, func(l Layer) bool {
			return slices.ContainsFunc(l.Blocks, func(b Block) bool { return b.ID == block })
		}) {
			return &v.Windows[i]
		}
	}
	return nil
}

// ratio is the share of the window that a sidebar of width columns needs, when share of it gives columns now.
func ratio(width, columns int, share float64) float64 {
	return math.Min(0.5, math.Max(0.04, share*float64(width)/float64(max(1, columns))))
}

// addSidebar puts a sidebar on the left of a window that has none. on names the time it was turned on, so that two
// processes that do this at once add only one.
func (r *Rex) addSidebar(session string, window Window, command, on string, shared store) error {
	root := window.root()
	if root == nil || window.sidebar() != nil {
		return nil
	}
	// It has to use the server and the shared files that this process uses.
	env := args{}
	for _, name := range []string{"REX_SERVER", "XDG_STATE_HOME"} {
		if value := os.Getenv(name); value != "" {
			env[name] = value
		}
	}
	options := args{"command": []string{command}, "env": env, "path_prepend": []string{filepath.Dir(command)}}
	shape, known := shared.shape()
	if known {
		options["size"] = args{"columns": shape.Columns, "rows": shape.Rows}
	} else {
		shape.Share = 0.2
	}
	anchor := root.Block
	if root.Split != nil {
		anchor = root.Split.ID
	}
	return r.call("session.new_split", args{
		"session_id": session, "anchor_id": anchor, "direction": "horizontal", "side": "before", "ratio": shape.Share,
		"focus": false, "idempotency_key": "sidebar-" + on + window.ID,
		"layout": args{"block": args{"flavor": terminal + ".shell", "label": label, "options": options}},
	}, nil)
}

// setShare moves the border on the right of the sidebar.
func (r *Rex) setShare(session string, window Window, sidebar string, share float64) error {
	next := window.root().Split.After
	for next.Split != nil {
		next = next.Split.Before
	}
	return r.call("session.resize_pane", args{
		"session_id": session, "direction": "horizontal", "before_block_id": sidebar, "after_block_id": next.Block, "ratio": share,
	}, nil)
}

// share is how much of the window the sidebar has, or 0 if it isn't the left side of the whole window.
func (w Window) share(sidebar string) float64 {
	if root := w.root(); root != nil && root.Split != nil && root.Split.Before.Block == sidebar {
		return root.Split.Ratio
	}
	return 0
}

// nextPane is where focus goes when it reached the sidebar by a shortcut from pane from: on around the window.
func nextPane(panes []Block, from string) string {
	if len(panes) == 0 {
		return ""
	}
	switch i := slices.IndexFunc(panes, func(b Block) bool { return b.ID == from }); i {
	case 0:
		return panes[len(panes)-1].ID
	case -1, len(panes) - 1:
		return panes[0].ID
	default:
		return from
	}
}
