package main

import (
	"bytes"
	"io"
	"net/http"
	"strings"
	"testing"

	"github.com/hashicorp/raft"
)

type memorySink struct{ bytes.Buffer }

func (*memorySink) ID() string    { return "test" }
func (*memorySink) Cancel() error { return nil }
func (*memorySink) Close() error  { return nil }

func TestRestore(t *testing.T) {
	var p pool
	put := func(from, to byte, data string) bool {
		cmd := make([]byte, 2*tokenSize)
		cmd[0], cmd[tokenSize] = from, to
		return p.Apply(&raft.Log{Data: append(cmd, data...)}).(bool)
	}
	if !put(0, 1, "first") || put(0, 2, "second") || put(1, 1, "reused") {
		t.Fatal("invalid create or update")
	}
	old, err := p.Snapshot()
	if err != nil {
		t.Fatal(err)
	}
	defer old.Release()
	if !put(1, 2, "second") || put(1, 3, "stale") || !put(2, 3, "first") || put(1, 4, "wrong") {
		t.Fatal("invalid write after conflict")
	}
	out := &memorySink{}
	if err := old.Persist(out); err != nil {
		t.Fatal(err)
	}
	if err := p.Restore(io.NopCloser(out)); err != nil {
		t.Fatal(err)
	}
	get := p.Apply(&raft.Log{}).(snapshot)
	if string(get.data) != "first" || get.tag[0] != 1 {
		t.Fatal("mutable snapshot")
	}
	for _, input := range [][]byte{nil, make([]byte, tokenSize+1), make([]byte, tokenSize+maxPool+1)} {
		if err := p.Restore(io.NopCloser(bytes.NewReader(input))); err == nil {
			t.Fatal("invalid snapshot restored")
		}
	}
	if !put(1, 5, "") || put(0, 6, "empty") {
		t.Fatal("empty bytes must still have a version")
	}
}

func TestPreconditions(t *testing.T) {
	strong := "\"" + strings.Repeat("ab", tokenSize) + "\""
	create := http.Header{"If-None-Match": []string{"*"}}
	update := http.Header{"If-Match": []string{strong}}
	for _, h := range []http.Header{create, update} {
		if _, ok := precondition(h); !ok {
			t.Fatalf("invalid %v", h)
		}
	}
	for _, tag := range []string{"", "*", "W/" + strong, strings.ToUpper(strong), strong + "," + strong, "\"" + strings.Repeat("0", 2*tokenSize) + "\""} {
		if _, ok := precondition(http.Header{"If-Match": []string{tag}}); ok {
			t.Fatalf("accepted %q", tag)
		}
	}
	create.Set("If-Match", strong)
	update.Add("If-Match", strong)
	for _, h := range []http.Header{nil, create, update} {
		if _, ok := precondition(h); ok {
			t.Fatalf("accepted %v", h)
		}
	}
}

func TestMembers(t *testing.T) {
	const members = "127.0.0.1:8000,127.0.0.1:8001,127.0.0.1:8002"
	s := settings{dir: "test", local: "127.0.0.1:8001", members: members}
	if _, err := s.membership(); err != nil {
		t.Fatal(err)
	}
	for _, group := range []string{s.local, members + ",127.0.0.1:8004", s.local + "," + s.local + "," + s.local, "127.0.0.1:8000," + s.local + ",0.0.0.0:8002", strings.ReplaceAll(members, "8001", "9001")} {
		s.members = group
		if _, err := s.membership(); err == nil {
			t.Fatal("invalid membership accepted")
		}
	}
}
