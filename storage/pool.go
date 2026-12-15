package main

import (
	"bytes"
	"crypto/rand"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net/http"
	"time"

	"github.com/hashicorp/raft"
)

const (
	tokenSize = 16
	maxPool   = raft.SuggestedMaxDataSize - 2*tokenSize
)

type version [tokenSize]byte

// A read is an empty command. A write carries the expected and proposed
// versions before the body, so replicas never generate randomness on apply.
type pool struct{ current snapshot }
type snapshot struct {
	tag  version
	data []byte
}

func (p *pool) Apply(entry *raft.Log) any {
	cmd := entry.Data
	if len(cmd) == 0 {
		return p.current
	}
	if len(cmd) < 2*tokenSize || len(cmd) > raft.SuggestedMaxDataSize || version(cmd) != p.current.tag {
		return false
	}
	next := version(cmd[tokenSize:])
	if next == (version{}) || next == p.current.tag {
		return false
	}
	p.current = snapshot{next, bytes.Clone(cmd[2*tokenSize:])}
	return true
}

func (p *pool) Snapshot() (raft.FSMSnapshot, error) {
	return p.current, nil
}

func (s snapshot) Persist(sink raft.SnapshotSink) error {
	if _, err := io.Copy(sink, io.MultiReader(bytes.NewReader(s.tag[:]), bytes.NewReader(s.data))); err != nil {
		return errors.Join(err, sink.Cancel())
	}
	return sink.Close()
}

func (s snapshot) Release() {}

func (p *pool) Restore(source io.ReadCloser) error {
	defer source.Close()
	var next snapshot
	if _, err := io.ReadFull(source, next.tag[:]); err != nil {
		return err
	}
	data, err := io.ReadAll(io.LimitReader(source, maxPool+1))
	if err != nil {
		return err
	}
	if len(data) > maxPool || (next.tag == (version{}) && len(data) > 0) {
		return errors.New("invalid pool snapshot")
	}
	next.data = data
	p.current = next
	return nil
}

func precondition(h http.Header) (version, bool) {
	var token version
	create, update := h.Values("If-None-Match"), h.Values("If-Match")
	if len(create) > 0 {
		return token, len(create) == 1 && create[0] == "*" && len(update) == 0
	}
	if len(update) != 1 {
		return token, false
	}
	s := update[0]
	if len(s) != 2*tokenSize+2 || s[0] != '"' || s[len(s)-1] != '"' {
		return token, false
	}
	_, err := hex.Decode(token[:], []byte(s[1:len(s)-1]))
	return token, err == nil && token != (version{}) && s == fmt.Sprintf("%q", hex.EncodeToString(token[:]))
}

func api(node *raft.Raft) http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("/ready", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-store")
		if node.State() != raft.Leader {
			w.WriteHeader(http.StatusServiceUnavailable)
			return
		}
		w.WriteHeader(http.StatusNoContent)
	})
	mux.HandleFunc("/pool", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-store")
		var cmd []byte
		switch r.Method {
		case http.MethodGet:
		case http.MethodPut:
			expected, valid := precondition(r.Header)
			if !valid {
				http.Error(w, "Supply one strong If-Match or If-None-Match: *", 428)
				return
			}
			data, err := io.ReadAll(http.MaxBytesReader(w, r.Body, maxPool))
			if err != nil {
				var limit *http.MaxBytesError
				if errors.As(err, &limit) {
					w.WriteHeader(http.StatusRequestEntityTooLarge)
				} else {
					w.WriteHeader(http.StatusBadRequest)
				}
				return
			}
			cmd = make([]byte, 2*tokenSize, 2*tokenSize+len(data))
			copy(cmd, expected[:])
			rand.Read(cmd[tokenSize:])
			cmd = append(cmd, data...)
		default:
			w.Header().Set("Allow", "GET, PUT")
			w.WriteHeader(http.StatusMethodNotAllowed)
			return
		}
		// A leader hint cannot authorize a read. Both methods wait for Apply.
		f := node.Apply(cmd, 2*time.Second)
		if f.Error() != nil {
			http.Error(w, "Unconfirmed. Reload from the leader.", http.StatusServiceUnavailable)
			return
		}
		switch v := f.Response().(type) {
		case snapshot:
			if v.tag == (version{}) {
				w.WriteHeader(http.StatusNotFound)
				return
			}
			w.Header().Set("ETag", fmt.Sprintf("%q", hex.EncodeToString(v.tag[:])))
			w.Header().Set("Content-Type", "application/octet-stream")
			w.Write(v.data)
		case bool:
			if v {
				w.WriteHeader(http.StatusNoContent)
			} else {
				w.WriteHeader(http.StatusPreconditionFailed)
			}
		default:
			w.WriteHeader(http.StatusServiceUnavailable)
		}
	})
	return mux
}
