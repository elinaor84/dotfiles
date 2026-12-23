package main

import (
	"fmt"
	"io"
	"regexp"
	"strconv"
)

type Input struct {
	// Where the mouse was pressed or moved to, from 0.
	X, Y    int
	Pressed bool
	Moved   bool
	Wheel   int
	// Focused says this pane just got focus.
	Focused    bool
	Background *[3]int
	// Recolored says the terminal changed its colors.
	Recolored bool
}

var sequence = regexp.MustCompile(`\x1b\[<(\d+);(\d+);(\d+)([Mm])|\x1b\]11;rgb:([0-9a-fA-F]+)/([0-9a-fA-F]+)/([0-9a-fA-F]+)(?:\x07|\x1b\\)|\x1b\[\?997;\d+n|\x1b\[([IO])`)

// parse takes the known sequences out of data, and returns the end that may still become one.
func parse(data []byte) (inputs []Input, rest []byte) {
	end := 0
	for _, m := range sequence.FindAllSubmatchIndex(data, -1) {
		end = m[1]
		part := func(i int) string { return string(data[m[2*i]:m[2*i+1]]) }
		switch {
		case m[2] >= 0:
			code, _ := strconv.Atoi(part(1))
			x, _ := strconv.Atoi(part(2))
			y, _ := strconv.Atoi(part(3))
			switch {
			case code == 64:
				inputs = append(inputs, Input{Wheel: -1})
			case code == 65:
				inputs = append(inputs, Input{Wheel: 1})
			case code == 0 && part(4) == "M":
				inputs = append(inputs, Input{X: x - 1, Y: y - 1, Pressed: true})
			case code == 35:
				inputs = append(inputs, Input{X: x - 1, Y: y - 1, Moved: true})
			}
		case m[10] >= 0:
			var color [3]int
			for i := range color {
				digits := part(5 + i)
				value, _ := strconv.ParseInt(digits, 16, 64)
				color[i] = int(value * 255 / (1<<(4*len(digits)) - 1))
			}
			inputs = append(inputs, Input{Background: &color})
		case m[16] >= 0:
			if part(8) == "I" {
				inputs = append(inputs, Input{Focused: true})
			}
		default:
			inputs = append(inputs, Input{Recolored: true})
		}
	}
	rest = data[end:]
	if len(rest) > 64 {
		rest = nil
	}
	return inputs, rest
}

func readInput(from io.Reader, to chan<- Input) {
	buffer := make([]byte, 4096)
	var pending []byte
	for {
		n, err := from.Read(buffer)
		if err != nil {
			return
		}
		var inputs []Input
		inputs, pending = parse(append(pending, buffer[:n]...))
		for _, input := range inputs {
			to <- input
		}
	}
}

// highlight is the background a little darker, as the escape sequence that sets it.
func highlight(background [3]int) string {
	shade := func(v int) int { return v * 6 / 10 }
	if background[0]+background[1]+background[2] > 3*128 {
		shade = func(v int) int { return v * 92 / 100 }
	}
	return fmt.Sprintf("\x1b[48;2;%d;%d;%dm", shade(background[0]), shade(background[1]), shade(background[2]))
}
