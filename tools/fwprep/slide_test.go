// SPDX-License-Identifier: GPL-3.0-or-later

package main

import "testing"

// A plain arm64 cache's slide info v2 (an iPhone SE's iOS 15): one page with a chain of three
// pointers from its start, one whose chains start in the extras, one with no rebase.
func TestApplySlideV2(t *testing.T) {
	const pageSize, data, info = 0x1000, 0x1000, 0x4000
	b := make([]byte, info+0x100)
	le.PutUint32(b[info:], 2)
	le.PutUint32(b[info+4:], pageSize)
	le.PutUint32(b[info+8:], 40)  // page starts
	le.PutUint32(b[info+12:], 3)  // pages
	le.PutUint32(b[info+16:], 48) // extras
	le.PutUint32(b[info+20:], 2)
	const deltaMask = 0x00FFFF0000000000
	le.PutUint64(b[info+24:], deltaMask)
	le.PutUint64(b[info+32:], 0x10)                      // value_add
	le.PutUint16(b[info+40:], 0x10/4)                    // page 0: a chain at 0x10
	le.PutUint16(b[info+42:], slideV2Extra|0)            // page 1: the extras from 0
	le.PutUint16(b[info+44:], slideV2NoRebase)           // page 2
	le.PutUint16(b[info+48:], 0x8/4)                     // page 1's first chain, at 0x8
	le.PutUint16(b[info+50:], slideV2End|0x20/4)         // and its last, at 0x20
	link := func(n uint64) uint64 { return n / 4 << 40 } // the delta, in 4-byte units
	put := func(at, raw uint64) { le.PutUint64(b[data+at:], raw) }
	put(0x10, link(8)|0x180000000)
	put(0x18, link(0x10)|0) // a null pointer in the chain stays null
	put(0x28, 0x180000100)
	put(pageSize+0x8, 0xC000_0001_8000_0200) // the tag byte is the pointer's
	put(pageSize+0x20, 0x180000300)
	put(2*pageSize, 0x1234)
	m := mapping{addr: 0x180000000, size: 3 * pageSize, foff: data, sfoff: info, sfsize: 0x100}
	n, err := applySlide(b, m)
	if err != nil || n != 5 {
		t.Fatalf("applySlide: %d, %v", n, err)
	}
	for _, c := range []struct{ at, want uint64 }{
		{0x10, 0x180000010}, {0x18, 0}, {0x28, 0x180000110},
		{pageSize + 0x8, 0xC000_0001_8000_0210}, {pageSize + 0x20, 0x180000310}, {2 * pageSize, 0x1234},
	} {
		if got := le.Uint64(b[data+c.at:]); got != c.want {
			t.Errorf("at %#x: %#x, want %#x", c.at, got, c.want)
		}
	}
}
