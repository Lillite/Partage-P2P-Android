package main

import (
	"context"
	"errors"
	"fmt"
	"github.com/bh90210/soul"
	"github.com/bh90210/soul/client"
	"github.com/bh90210/soul/peer"
	"net"
	"os"
	"path"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"
)

type soulSession struct {
	c            *client.Client
	s            *client.State
	ctx          context.Context
	cancel       context.CancelFunc
	mu           sync.Mutex
	generation   int
	hits         map[string]*client.File
	searchCancel context.CancelFunc
	busy         map[string]bool
}

func openSoul(input command) (network, error) {
	host, p, e := net.SplitHostPort(input.Address)
	if e != nil {
		return nil, fmt.Errorf("Adresse Soulseek invalide")
	}
	port, e := strconv.Atoi(p)
	if e != nil || input.Nick == "" || input.Password == "" {
		return nil, fmt.Errorf("Identifiants Soulseek requis")
	}
	cfg := client.DefaultConfig()
	cfg.OwnHostname = "0.0.0.0"
	listener, e := net.Listen("tcp4", "0.0.0.0:0")
	if e != nil {
		return nil, e
	}
	cfg.OwnPort = listener.Addr().(*net.TCPAddr).Port
	listener.Close()
	cfg.OwnPortObfuscated = 0
	cfg.SoulSeekAddress = host
	cfg.SoulSeekPort = port
	cfg.Username = input.Nick
	cfg.Password = input.Password
	cfg.SharedFiles = 0
	cfg.SharedFolders = 0
	cfg.AcceptChildren = false
	cfg.DownloadFolder = os.Args[1]
	cfg.MaxFileConnections = 3
	cfg.MaxPeers = 64
	cfg.Timeout = 20 * time.Second
	cfg.LoginTimeout = 20 * time.Second
	// Only an explicitly populated sharing folder may be announced.
	cfg.Library = filepath.Join(os.Args[1], "shared")
	if e = os.MkdirAll(cfg.Library, 0700); e != nil {
		return nil, e
	}
	cl, e := client.New(cfg)
	if e != nil {
		return nil, e
	}
	ctx, cancel := context.WithCancel(context.Background())
	if e = cl.Dial(ctx, cancel); e != nil {
		cancel()
		return nil, e
	}
	st := client.NewState(cl)
	if e = st.Login(ctx); e != nil {
		cancel()
		cl.Close()
		return nil, e
	}
	x := &soulSession{c: cl, s: st, ctx: ctx, cancel: cancel, hits: map[string]*client.File{}, busy: map[string]bool{}}
	go func() {
		for {
			select {
			case <-ctx.Done():
				return
			case <-st.Incoming:
			}
		}
	}()
	send(event{Type: "connected", Detail: host})
	return x, nil
}
func (s *soulSession) command(c command) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	switch c.Op {
	case "search":
		if s.searchCancel != nil {
			s.searchCancel()
		}
		ctx, cancel := context.WithTimeout(s.ctx, 75*time.Second)
		s.searchCancel = cancel
		s.generation++
		gen := s.generation
		s.hits = map[string]*client.File{}
		rows, e := s.s.Search(ctx, c.Query, soul.NewToken())
		if e != nil {
			return e
		}
		go func() {
			for {
				select {
				case <-ctx.Done():
					return
				case f, ok := <-rows:
					if !ok {
						return
					}
					if f == nil || f.File == nil || f.Name == "" {
						continue
					}
					s.mu.Lock()
					if gen == s.generation && len(s.hits) < 500 {
						key := f.Username + "|" + f.Name
						if _, seen := s.hits[key]; !seen {
							s.hits[key] = f
							send(event{Type: "hit", ID: key, Name: path.Base(strings.ReplaceAll(f.Name, "\\", "/")), Peer: f.Username, Size: f.Size})
						}
					}
					s.mu.Unlock()
				}
			}
		}()
	case "get":
		f := s.hits[c.ID]
		if f == nil || s.busy[c.ID] {
			return fmt.Errorf("Résultat indisponible ou déjà en file")
		}
		if len(s.busy) >= 3 {
			return fmt.Errorf("Trois transferts Soulseek sont déjà en cours")
		}
		s.busy[c.ID] = true
		// Keep the remote filename for the protocol; use a random local basename for all disk access.
		selected := *f
		selected.LocalName = filepath.Base(stage())
		id := c.ID
		name := path.Base(strings.ReplaceAll(f.Name, "\\", "/"))
		go func() {
			defer func() { s.mu.Lock(); delete(s.busy, id); s.mu.Unlock() }()
			dst := filepath.Join(os.Args[1], selected.LocalName)
			ctx, cancel := context.WithCancel(s.ctx)
			defer cancel()
			status, fail := s.s.Download(ctx, &selected)
			send(event{Type: "queued", ID: id, Name: name})
			for {
				select {
				case <-ctx.Done():
					os.Remove(dst)
					return
				case _, ok := <-status:
					if !ok {
						status = nil
					}
				case err, ok := <-fail:
					st, e := os.Stat(dst)
					if ok && errors.Is(err, peer.ErrComplete) && e == nil && uint64(st.Size()) == selected.Size {
						send(event{Type: "file", ID: id, Name: name, Path: dst, Size: selected.Size})
					} else {
						os.Remove(dst)
						report(fmt.Errorf("Transfert Soulseek interrompu pour %s", name))
					}
					return
				}
			}
		}()
	}
	return nil
}
func (s *soulSession) close() { s.cancel(); s.c.Close() }
