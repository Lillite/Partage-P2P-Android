package main

import (
	"encoding/base32"
	"fmt"
	"github.com/aler9/dctk"
	"github.com/aler9/dctk/pkg/log"
	"net/url"
	"os"
	"path"
	"strings"
)

type dcHit struct {
	result *dctk.SearchResult
	name   string
}
type dcFile struct {
	id, name, path string
	size           uint64
}
type dcNetwork struct {
	room     room
	client   *dctk.Client
	hits     map[string]dcHit
	files    map[*dctk.Download]dcFile
	ready    bool
	query    string
	share    string
	nickname string
	passive  bool
	adc      bool
}

func openDC(cfg command) (network, error) {
	u, e := url.Parse(cfg.Address)
	if e != nil || u.Hostname() == "" || u.User != nil {
		return nil, fmt.Errorf("Adresse de hub invalide")
	}
	conf := dctk.ClientConf{HubURL: u.String(), HubAddresses: cfg.HubIPs, Nick: cfg.Nick, Password: cfg.Password, IsPassive: cfg.PublicIP == "", IP: cfg.PublicIP,
		ClientString: "PartageP2P", ClientVersion: "0.3.3", DownloadMaxParallel: 3, HubConnTries: 2, LogLevel: log.LevelError}
	if !conf.IsPassive {
		if cfg.Port < 1024 || cfg.Port > 65534 {
			return nil, fmt.Errorf("Port actif invalide")
		}
		conf.TCPPort = uint(cfg.Port)
		conf.UDPPort = uint(cfg.Port)
		conf.TLSPort = uint(cfg.Port + 1)
	}
	if b, e := base32.StdEncoding.WithPadding(base32.NoPadding).DecodeString(cfg.PID); e == nil && len(b) == len(conf.PID) {
		copy(conf.PID[:], b)
	}
	conf.HubManualConnect = cfg.Share != ""
	cl, e := dctk.NewClient(conf)
	if e != nil {
		return nil, e
	}
	d := &dcNetwork{client: cl, share: cfg.Share, nickname: cfg.Nick, passive: conf.IsPassive, hits: make(map[string]dcHit), files: make(map[*dctk.Download]dcFile)}
	d.setupRoom()
	if cfg.Share != "" {
		cl.OnInitialized = func() {
			send(event{Type: "phase", Detail: "Indexation du dossier partagé…"})
			cl.ShareAdd("Partage", cfg.Share)
		}
		first := true
		cl.OnShareIndexed = func() {
			if first {
				first = false
				send(event{Type: "phase", Detail: "Ouverture de la connexion TCP ou TLS…"})
				cl.HubConnect()
			}
		}
	}
	cl.OnHubConnected = func() { d.ready = true; send(event{Type: "connected", Detail: u.Host}) }
	cl.OnHubError = func(err error) {
		d.ready = false
		detail := err.Error()
		if e, ok := err.(interface{ Timeout() bool }); ok && e.Timeout() {
			detail = "Le hub n’a pas terminé la négociation dans les 15 secondes."
		}
		send(event{Type: "disconnected", Detail: detail})
	}
	cl.OnSearchResult = func(r *dctk.SearchResult) {
		if r == nil || r.IsDir || r.Peer == nil || r.TTH == nil || d.query == "" || len(d.hits) >= 500 {
			return
		}
		clean := strings.ReplaceAll(r.Path, "\\", "/")
		lower := strings.ToLower(clean)
		for _, word := range strings.Fields(d.query) {
			if !strings.Contains(lower, word) {
				return
			}
		}
		id := r.Peer.Nick + ":" + r.TTH.String()
		if _, exists := d.hits[id]; exists {
			return
		}
		name := path.Base(clean)
		d.hits[id] = dcHit{r, name}
		send(event{Type: "hit", ID: id, Name: name, Size: r.Size, Peer: r.Peer.Nick})
	}
	cl.OnDownloadSuccessful = func(v *dctk.Download) {
		if d.finishList(v, true) {
			return
		}
		f, ok := d.files[v]
		delete(d.files, v)
		if !ok {
			return
		}
		st, e := os.Stat(f.path)
		if e != nil || uint64(st.Size()) != f.size {
			os.Remove(f.path)
			report(fmt.Errorf("Taille du fichier DC incohérente"))
			return
		}
		send(event{Type: "file", ID: f.id, Name: f.name, Path: f.path, Size: f.size})
	}
	cl.OnDownloadError = func(v *dctk.Download) {
		if d.finishList(v, false) {
			return
		}
		f := d.files[v]
		delete(d.files, v)
		os.Remove(f.path)
		send(event{Type: "error", ID: f.id, Name: f.name, Detail: "Échec du transfert de " + f.name})
	}
	go cl.Run()
	return d, nil
}
func (d *dcNetwork) command(c command) error {
	var err error
	d.client.Safe(func() {
		if !d.ready {
			err = fmt.Errorf("La connexion au hub est en cours")
			return
		}
		switch c.Op {
		case "findlist":
			d.findList(c.Peer)
		case "stopfind":
			d.stopFind()
		case "browse":
			d.stopFind()
			if cause := d.browse(c); cause != nil {
				send(event{Type: "listfail", Peer: c.Peer, Detail: cause.Error()})
			}
		case "getlisted":
			err = d.fileFromList(c)
		case "say", "pm":
			msg := strings.TrimSpace(c.Message)
			if msg == "" || len(msg) > 4000 || strings.ContainsAny(msg, "\r\n\x00") {
				err = fmt.Errorf("Message vide, trop long ou multiligne")
				return
			}
			if c.Op == "say" {
				d.client.MessagePublic(msg)
			} else {
				p := d.client.Peers()[c.Peer]
				if p == nil {
					err = fmt.Errorf("Utilisateur hors ligne")
					return
				}
				d.client.MessagePrivate(p, msg)
				send(event{Type: "sentpm", Peer: c.Peer, Detail: msg})
			}
		case "refresh":
			if d.share != "" {
				d.client.ShareAdd("Partage", d.share)
			}
		case "search":
			d.hits = make(map[string]dcHit)
			d.query = strings.ToLower(c.Query)
			err = d.client.Search(dctk.SearchConf{Query: c.Query})
		case "get":
			h, ok := d.hits[c.ID]
			if !ok {
				err = fmt.Errorf("Résultat expiré")
				return
			}
			err = d.receive(h.result.Peer, *h.result.TTH, h.name, h.result.Size)
		}
	})
	return err
}
func (d *dcNetwork) close() { _ = d.client.Close() }
