package main

import (
	"encoding/binary"
	"unicode/utf8"
)

// Compact Baboon primitives used by gateway_generated.go. The reader never
// allocates from a length until it fits in the bounded transport frame.
type uebaReader struct {
	data    []byte
	invalid bool
}

func (r *uebaReader) complete() bool { return !r.invalid && len(r.data) == 0 }

func (r *uebaReader) byte() byte {
	if len(r.data) == 0 {
		r.invalid = true
		return 0
	}
	v := r.data[0]
	r.data = r.data[1:]
	return v
}

func (r *uebaReader) header() {
	if r.byte() != 0 {
		r.invalid = true
	}
}

func (r *uebaReader) text() string {
	size, n := binary.Uvarint(r.data)
	if n <= 0 || (n > 1 && r.data[n-1] == 0) || size > uint64(len(r.data)-n) {
		r.invalid = true
		return ""
	}
	end := n + int(size)
	text := r.data[n:end]
	r.data = r.data[end:]
	if !utf8.Valid(text) {
		r.invalid = true
		return ""
	}
	return string(text)
}

func (r *uebaReader) optional() *string {
	switch r.byte() {
	case 0:
		return nil
	case 1:
		v := r.text()
		return &v
	default:
		r.invalid = true
		return nil
	}
}

func appendString(b []byte, v string) []byte {
	return append(binary.AppendUvarint(b, uint64(len(v))), v...)
}

func appendOptional(b []byte, v *string) []byte {
	if v == nil {
		return append(b, 0)
	}
	return appendString(append(b, 1), *v)
}
