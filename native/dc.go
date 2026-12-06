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
	client *dctk.Client
	hits   map[string]dcHit
	files  map[*dctk.Download]dcFile
	ready  bool
	query  string
	share  string
}

func openDC(cfg command) (network, error) {
	u, e := url.Parse(cfg.Address)
	if e != nil || u.Hostname() == "" || u.User != nil {
		return nil, fmt.Errorf("Adresse de hub invalide")
	}
	conf := dctk.ClientConf{HubURL: u.String(), Nick: cfg.Nick, Password: cfg.Password, IsPassive: cfg.PublicIP == "", IP: cfg.PublicIP,
		ClientString: "PartageP2P", ClientVersion: "0.2.0", DownloadMaxParallel: 3, HubConnTries: 2, LogLevel: log.LevelError}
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
	d := &dcNetwork{client: cl, share: cfg.Share, hits: make(map[string]dcHit), files: make(map[*dctk.Download]dcFile)}
	if cfg.Share != "" {
		cl.OnInitialized = func() { cl.ShareAdd("Partage", cfg.Share) }
		first := true
		cl.OnShareIndexed = func() {
			if first {
				first = false
				cl.HubConnect()
			}
		}
	}
	cl.OnHubConnected = func() { d.ready = true; send(event{Type: "connected", Detail: u.Host}) }
	cl.OnHubError = func(err error) { d.ready = false; report(err) }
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
		f := d.files[v]
		delete(d.files, v)
		os.Remove(f.path)
		report(fmt.Errorf("Le transfert DC a échoué pour %s", f.name))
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
			for _, f := range d.files {
				if f.id == c.ID {
					err = fmt.Errorf("Déjà en file")
					return
				}
			}
			dst := stage()
			v, e := d.client.DownloadFile(dctk.DownloadConf{Peer: h.result.Peer, TTH: *h.result.TTH, SavePath: dst})
			if e != nil {
				err = e
				return
			}
			d.files[v] = dcFile{c.ID, h.name, dst, h.result.Size}
			send(event{Type: "queued", ID: c.ID, Name: h.name})
		}
	})
	return err
}
func (d *dcNetwork) close() { _ = d.client.Close() }
