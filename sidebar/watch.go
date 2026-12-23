package main

import (
	"context"
	"os"
	"os/exec"
	"syscall"
)

// startWatcher starts the process that adds the sidebar to new tabs and keeps pinned spaces, unless it runs already.
func startWatcher(shared store) error {
	free := shared.lock()
	if free == nil {
		return nil
	}
	free.Close()
	return startApart("watch")
}

// startApart runs this program in a process that outlives this pane.
func startApart(mode string) error {
	self, err := os.Executable()
	if err != nil {
		return err
	}
	command := exec.Command(self, mode)
	command.Dir = "/"
	command.SysProcAttr = &syscall.SysProcAttr{Setsid: true}
	if err := command.Start(); err != nil {
		return err
	}
	return command.Process.Release()
}

// watch adds the sidebar to every tab that has none and brings pinned spaces back. It ends with Rex, or when the
// sidebar is off and nothing is pinned.
func watch() error {
	shared, err := openStore()
	if err != nil {
		return err
	}
	lock := shared.lock()
	if lock == nil {
		return nil
	}
	defer lock.Close()
	rex, err := connect(context.Background())
	if err != nil {
		return err
	}
	changes := Changes{Sessions: true}
	keeper := Keeper{rex: rex, shared: shared, replaced: map[string]string{}}
	for shared.read("on") != "" || shared.hasPins() {
		if changes.Sessions {
			sessions, err := rex.sessions()
			if err != nil {
				return err
			}
			keeper.update(sessions)
			for _, session := range sessions {
				changes.view(session.ID)
			}
		}
		for id := range changes.Views {
			view, err := rex.view(id)
			if isGone(err) {
				continue
			} else if err != nil {
				return err
			}
			keeper.rename(view.Session)
			// A tab may close meanwhile, and the next change is another chance.
			_ = rex.addSidebars(view, shared)
		}
		select {
		case <-rex.Changed:
			changes = rex.takeChanges()
		case <-rex.Closed:
			return nil
		}
	}
	return nil
}

func (r *Rex) addSidebars(view View, shared store) error {
	on := shared.read("on")
	if on == "" {
		return nil
	}
	command, err := os.Executable()
	if err != nil {
		return err
	}
	for _, window := range view.Windows {
		if e := r.addSidebar(view.ID, window, command, on, shared); e != nil && !isGone(e) {
			err = e
		}
	}
	return err
}
