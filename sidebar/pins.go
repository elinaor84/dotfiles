package main

import "slices"

// shell is the layout of a tab with nothing but a shell in this folder.
func shell(folder string) args {
	options := args{}
	if folder != "" {
		options["cwd"] = folder
	}
	return args{"block": args{"flavor": terminal + ".shell", "options": options}}
}

// folder is where the program in front of a pane works, or empty if Rex doesn't know.
func (r *Rex) folder(session, block string) string {
	var process struct{ Foreground struct{ Cwd string } }
	_ = r.onBlock("process", session, block, &process)
	return process.Foreground.Cwd
}

// Keeper brings pinned spaces back. It only knows the spaces it has seen, so one that Rex hasn't restored yet after a
// restart doesn't count as gone.
type Keeper struct {
	rex    *Rex
	shared store
	seen   []Session
	// replaced holds the space that took the place of a closed one, by the ID of the closed one.
	replaced map[string]string
}

// rename keeps the names up to date, as a space comes back with the one it had.
func (k *Keeper) rename(session Session) {
	for i := range k.seen {
		if k.seen[i].ID == session.ID {
			k.seen[i].Label = session.Label
		}
	}
}

// update compares the spaces there are with the ones there were.
func (k *Keeper) update(now []Session) {
	is := func(id string) func(Session) bool { return func(s Session) bool { return s.ID == id } }
	for i, gone := range k.seen {
		folder, pinned := k.shared.pinned(gone.ID)
		if !pinned || slices.ContainsFunc(now, is(gone.ID)) {
			continue
		}
		var created struct {
			ID string `json:"session_id"`
		}
		err := k.rex.call("session.create", args{
			"label": gone.Label, "initial_windows": []args{{"layout": shell(folder)}},
		}, &created)
		if err != nil || k.shared.pin(created.ID, folder) != nil {
			continue
		}
		k.shared.unpin(gone.ID)
		k.replaced[gone.ID] = created.ID
		for _, next := range k.seen[i+1:] {
			if slices.ContainsFunc(now, is(next.ID)) {
				_ = k.rex.call("session.move", args{"session_id": created.ID, "before_session_id": next.ID}, nil)
				break
			}
		}
	}
	for _, session := range now {
		if other := k.replaced[session.ID]; other != "" {
			delete(k.replaced, session.ID)
			k.undone(session.ID, other)
		}
	}
	k.seen = slices.Clone(now)
}

// undone takes the pin back to a space whose closing was undone. The one in its place goes, unless it's in use.
func (k *Keeper) undone(old, other string) {
	folder, pinned := k.shared.pinned(other)
	if !pinned || k.shared.pin(old, folder) != nil {
		return
	}
	k.shared.unpin(other)
	view, err := k.rex.view(other)
	if err != nil || len(view.Windows) != 1 || len(view.Windows[0].panes()) != 1 {
		return
	}
	if program, err := k.rex.program(other, view.Windows[0].panes()[0].ID); err == nil && isShell(program.Name) {
		_ = k.rex.call("session.destroy", args{"session_id": other}, nil)
	}
}
