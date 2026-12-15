package main

import (
	"bytes"
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/pem"
	"errors"
	"flag"
	"fmt"
	"log"
	"net"
	"net/http"
	"net/netip"
	"os"
	"os/signal"
	"path/filepath"
	"slices"
	"strings"
	"syscall"
	"time"

	"github.com/hashicorp/raft"
	raftboltdb "github.com/hashicorp/raft-boltdb/v2"
)

type settings struct {
	dir, local, members, listen string
	cert, key, peers, clients   string
	init                        bool
}

type streams struct {
	net.Listener
	config *tls.Config
}

func (s streams) Dial(address raft.ServerAddress, timeout time.Duration) (net.Conn, error) {
	return tls.DialWithDialer(&net.Dialer{Timeout: timeout}, "tcp", string(address), s.config)
}

type authorities struct {
	pool *x509.CertPool
	keys map[string]bool
}

func loadAuthorities(path string) (*authorities, error) {
	data, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	roots := &authorities{x509.NewCertPool(), make(map[string]bool)}
	for len(bytes.TrimSpace(data)) > 0 {
		block, rest := pem.Decode(data)
		if block == nil || block.Type != "CERTIFICATE" {
			return nil, fmt.Errorf("expected PEM certificates in %s", path)
		}
		cert, err := x509.ParseCertificate(block.Bytes)
		if err != nil || !cert.IsCA {
			return nil, fmt.Errorf("invalid CA certificate in %s", path)
		}
		roots.pool.AddCert(cert)
		roots.keys[string(cert.RawSubjectPublicKeyInfo)] = true
		data = rest
	}
	if len(roots.keys) == 0 {
		return nil, fmt.Errorf("no trusted certificates in %s", path)
	}
	return roots, nil
}

func (s settings) security() (*tls.Config, *tls.Config, error) {
	identity, err := tls.LoadX509KeyPair(s.cert, s.key)
	if err != nil {
		return nil, nil, err
	}
	host, _, err := net.SplitHostPort(s.local)
	if err != nil {
		return nil, nil, err
	}
	leaf, err := x509.ParseCertificate(identity.Certificate[0])
	if err != nil {
		return nil, nil, err
	}
	if err := leaf.VerifyHostname(host); err != nil {
		return nil, nil, err
	}
	peers, err := loadAuthorities(s.peers)
	if err != nil {
		return nil, nil, err
	}
	clients, err := loadAuthorities(s.clients)
	if err != nil {
		return nil, nil, err
	}
	for key := range peers.keys {
		if clients.keys[key] {
			return nil, nil, errors.New("use separate trust roots for workers and peers")
		}
	}
	peer := &tls.Config{MinVersion: tls.VersionTLS13, Certificates: []tls.Certificate{identity},
		ClientAuth: tls.RequireAndVerifyClientCert, ClientCAs: peers.pool, RootCAs: peers.pool}
	public := peer.Clone()
	public.ClientCAs = clients.pool
	return peer, public, nil
}

func (s settings) membership() (raft.Configuration, error) {
	var group raft.Configuration
	members := strings.Split(s.members, ",")
	slices.Sort(members)
	if len(members) < 3 || len(members)%2 == 0 || !slices.Contains(members, s.local) || s.dir == "" {
		return group, errors.New("supply a data directory and an odd group of at least three members including this peer")
	}
	for i, addr := range members {
		p, err := netip.ParseAddrPort(addr)
		if err != nil || p.String() != addr || p.Addr().IsUnspecified() || p.Addr().Is4In6() || p.Port() == 0 || (i > 0 && addr == members[i-1]) {
			return group, fmt.Errorf("invalid or duplicate member %q", addr)
		}
		group.Servers = append(group.Servers, raft.Server{
			ID: raft.ServerID(addr), Address: raft.ServerAddress(addr), Suffrage: raft.Voter,
		})
	}
	return group, nil
}

func (s settings) run(ctx context.Context) error {
	group, err := s.membership()
	if err != nil {
		return err
	}
	peer, client, err := s.security()
	if err != nil {
		return err
	}
	listener, err := tls.Listen("tcp", s.local, peer)
	if err != nil {
		return err
	}
	transport := raft.NewNetworkTransport(streams{listener, peer}, 3, 5*time.Second, os.Stderr)
	defer transport.Close()
	endpoint, err := tls.Listen("tcp", s.listen, client)
	if err != nil {
		return err
	}
	defer endpoint.Close()
	file := filepath.Join(s.dir, "raft.db")
	if s.init {
		if err := os.Mkdir(s.dir, 0700); err != nil {
			return fmt.Errorf("initialization requires a new directory: %w", err)
		}
	} else if _, err := os.Stat(file); err != nil {
		return fmt.Errorf("missing Raft data: %w", err)
	}
	store, err := raftboltdb.NewBoltStore(file)
	if err != nil {
		return err
	}
	defer store.Close()
	snapshots, err := raft.NewFileSnapshotStore(s.dir, 2, os.Stderr)
	if err != nil {
		return err
	}
	cfg := raft.DefaultConfig()
	cfg.LocalID = raft.ServerID(s.local)
	cfg.LogLevel = "WARN"
	// Restart must never create a new cluster or silently change voter identity.
	const key = "membership-v1"
	identity := fmt.Sprintf("%s %v", s.local, group.Servers)
	if s.init {
		if err := raft.BootstrapCluster(cfg, store, store, snapshots, transport, group); err != nil {
			return err
		}
		if err := store.Set([]byte(key), []byte(identity)); err != nil {
			return err
		}
	} else {
		previous, err := store.Get([]byte(key))
		if err != nil || string(previous) != identity {
			return errors.New("uninitialized or different Raft membership")
		}
		exists, err := raft.HasExistingState(store, store, snapshots)
		if err != nil || !exists {
			return errors.New("missing persisted Raft state")
		}
	}
	node, err := raft.NewRaft(cfg, &pool{}, store, store, snapshots, transport)
	if err != nil {
		return err
	}
	defer func() { _ = node.Shutdown().Error() }()
	service := &http.Server{Handler: api(node), ReadTimeout: 10 * time.Second, WriteTimeout: 12 * time.Second, IdleTimeout: 30 * time.Second}
	stopped := make(chan error, 1)
	go func() { stopped <- service.Serve(endpoint) }()
	select {
	case err := <-stopped:
		return err
	case <-ctx.Done():
		stop, cancel := context.WithTimeout(context.Background(), 12*time.Second)
		defer cancel()
		return service.Shutdown(stop)
	}
}

func main() {
	var s settings
	flag.StringVar(&s.dir, "data", "", "private persistent directory")
	flag.StringVar(&s.local, "peer", "", "this member's IP:port")
	flag.StringVar(&s.members, "members", "", "comma-separated peer addresses")
	flag.StringVar(&s.listen, "listen", "127.0.0.1:9443", "HTTPS listen address")
	flag.StringVar(&s.cert, "cert", "", "server and peer certificate chain (PEM)")
	flag.StringVar(&s.key, "key", "", "private key (PEM)")
	flag.StringVar(&s.peers, "peer-ca", "", "trust roots for this group only")
	flag.StringVar(&s.clients, "worker-ca", "", "trust roots for authorized workers only")
	flag.BoolVar(&s.init, "init", false, "initialize a new member of a new cluster")
	flag.Parse()
	ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer cancel()
	if err := s.run(ctx); err != nil {
		log.Fatal(err)
	}
}
