package main

/*
#cgo LDFLAGS: -framework CoreGraphics -framework CoreFoundation
#include <CoreGraphics/CoreGraphics.h>

static CGPoint pointer(void) {
	CGEventRef event = CGEventCreate(NULL);
	CGPoint at = CGEventGetLocation(event);
	CFRelease(event);
	return at;
}

static int isShortcutHeld(void) {
	CGEventFlags keys = kCGEventFlagMaskCommand | kCGEventFlagMaskControl | kCGEventFlagMaskAlternate;
	return (CGEventSourceFlagsState(kCGEventSourceStateHIDSystemState) & keys) != 0;
}
*/
import "C"

import "math"

type screenPoint C.CGPoint

func mousePosition() screenPoint { return screenPoint(C.pointer()) }

// isNear tells whether both points can be in one character cell.
func (a screenPoint) isNear(b screenPoint) bool {
	return math.Abs(float64(a.x-b.x)) < 16 && math.Abs(float64(a.y-b.y)) < 32
}

// isShortcutHeld tells whether a key such as ⌘ is down.
func isShortcutHeld() bool { return C.isShortcutHeld() != 0 }
