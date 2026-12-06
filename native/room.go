package main

import (
	"encoding/xml"
	"fmt"
	"github.com/aler9/dctk"
	"github.com/aler9/dctk/pkg/tiger"
	"io"
	"os"
	"path"
	"sort"
	"strconv"
	"strings"
)

type roomEntry struct {
	Name string `json:"name"`
	Dir  bool   `json:"dir,omitempty"`
	Size uint64 `json:"size,omitempty"`
	Hash string `json:"hash,omitempty"`
}
type directoryIndex map[string][]roomEntry
type listRequest struct {
	peer   *dctk.Peer
	file   string
	serial uint64
}
type room struct {
	lists      map[*dctk.Download]listRequest
	serial     uint64
	owner      *dctk.Peer
	index      directoryIndex
	candidates []string
	finding    bool
	attempts   int
	verified   map[*dctk.Peer]bool
	tried      map[*dctk.Peer]uint64
}

func (d *dcNetwork) setupRoom() {
	cl := d.client
	d.room.tried = make(map[*dctk.Peer]uint64)
	d.room.verified = make(map[*dctk.Peer]bool)
	d.room.lists = map[*dctk.Download]listRequest{}
	cl.OnHubInfo = func(field dctk.HubField, value string) {
		send(event{Type: "hubinfo", Name: string(field), Detail: value})
	}
	cl.OnHubProto = func(protocol string) {
		d.adc = protocol == "adc"
		send(event{Type: "phase", Detail: "Connexion établie · attente de l’admission " + strings.ToUpper(protocol) + "…"})
		send(event{Type: "hubinfo", Name: "protocol", Detail: protocol})
	}
	member := func(p *dctk.Peer) {
		if p != nil {
			send(event{Type: "member", Peer: p.Nick, Detail: p.Description, Size: p.ShareSize, Role: role(p), Mode: d.peerMode(p)})
		}
	}
	cl.OnPeerConnected = member
	cl.OnPeerUpdated = member
	cl.OnPeerDisconnected = func(p *dctk.Peer) {
		if p != nil {
			delete(d.room.tried, p)
			delete(d.room.verified, p)
			send(event{Type: "left", Peer: p.Nick})
		}
	}
	cl.OnMessagePublic = func(p *dctk.Peer, msg string) {
		sender := "Hub"
		if p != nil && p.Nick != "" {
			sender = p.Nick
		}
		send(event{Type: "chat", Peer: sender, Detail: msg})
	}
	cl.OnMessagePrivate = func(p *dctk.Peer, msg string) {
		if p != nil {
			send(event{Type: "private", Peer: p.Nick, Detail: msg})
		}
	}
}
func (d *dcNetwork) peerMode(p *dctk.Peer) string {
	if p.Nick == d.nickname {
		return "Moi"
	}
	if !d.adc {
		return ""
	}
	if p.TCP4 || p.TCP6 {
		return "Actif"
	}
	return "Aucun port entrant annoncé"
}

// Discovery is explicit, sequential and bounded. Manual browsing always selects the requested peer.
func (d *dcNetwork) findList(exclude string) {
	if d.room.finding {
		return
	}
	candidates := make([]*dctk.Peer, 0)
	for _, p := range d.client.Peers() {
		if p.Nick == d.nickname || p.Nick == exclude || p.IsBot || p.ShareSize == 0 {
			continue
		}
		passive := p.IsPassive
		if d.adc {
			passive = !p.TCP4 && !p.TCP6
		}
		if d.passive && passive {
			continue
		}
		candidates = append(candidates, p)
	}
	sort.Slice(candidates, func(i, j int) bool {
		a, b := candidates[i], candidates[j]
		if d.room.verified[a] != d.room.verified[b] {
			return d.room.verified[a]
		}
		if d.room.tried[a] != d.room.tried[b] {
			return d.room.tried[a] < d.room.tried[b]
		}
		if a.ShareSize != b.ShareSize {
			return a.ShareSize < b.ShareSize
		}
		return a.Nick < b.Nick
	})
	d.room.candidates = nil
	for _, p := range candidates {
		if len(d.room.candidates) == 4 {
			break
		}
		d.room.candidates = append(d.room.candidates, p.Nick)
	}
	d.room.attempts = 0
	d.room.finding = true
	d.nextList()
}

func (d *dcNetwork) stopFind() {
	if !d.room.finding {
		return
	}
	d.room.finding = false
	d.room.candidates = nil
	for dl, req := range d.room.lists {
		if req.serial == d.room.serial {
			dl.Close()
		}
	}
	d.room.serial++
	send(event{Type: "findend", Detail: "Recherche de partage arrêtée."})
}

func (d *dcNetwork) nextList() {
	for len(d.room.candidates) > 0 {
		peer := d.room.candidates[0]
		d.room.candidates = d.room.candidates[1:]
		if d.client.Peers()[peer] == nil {
			continue
		}
		d.room.attempts++
		send(event{Type: "finding", Peer: peer, Detail: fmt.Sprintf("Essai %d sur %d · %s", d.room.attempts, d.room.attempts+len(d.room.candidates), peer)})
		if err := d.browse(command{Peer: peer, Folder: "/", Refresh: true}); err == nil {
			return
		}
	}
	d.room.finding = false
	detail := "Aucun autre membre compatible avec ton mode de connexion n’annonce de fichiers."
	if d.room.attempts > 0 {
		detail = fmt.Sprintf("Aucune liste accessible après %d tentative(s) sur ce hub.", d.room.attempts)
	}
	send(event{Type: "findend", Detail: detail})
}

func role(p *dctk.Peer) string {
	if p.IsOperator {
		return "Opérateur"
	}
	if p.IsBot {
		return "Bot"
	}
	return ""
}
func validPart(s string) bool {
	return s != "" && s != "." && s != ".." && len(s) <= 1024 && !strings.ContainsAny(s, "/\\\x00")
}
func parseIndex(src io.Reader) (directoryIndex, error) {
	decoder := xml.NewDecoder(src)
	index := directoryIndex{"/": nil}
	dirs := []string{"/"}
	depth := 0
	entries := 0
	root := false
	for {
		tok, err := decoder.Token()
		if err == io.EOF {
			break
		}
		if err != nil {
			return nil, err
		}
		switch t := tok.(type) {
		case xml.StartElement:
			depth++
			if depth == 1 {
				if root || t.Name.Local != "FileListing" {
					return nil, fmt.Errorf("Format de liste inconnu")
				}
				root = true
				continue
			}
			if depth != len(dirs)+1 || (t.Name.Local != "Directory" && t.Name.Local != "File") {
				if err := decoder.Skip(); err != nil {
					return nil, err
				}
				depth--
				continue
			}
			var row roomEntry
			row.Dir = t.Name.Local == "Directory"
			for _, a := range t.Attr {
				switch a.Name.Local {
				case "Name":
					row.Name = a.Value
				case "Size":
					row.Size, err = strconv.ParseUint(a.Value, 10, 64)
					if err != nil {
						return nil, err
					}
				case "TTH":
					row.Hash = a.Value
				}
			}
			if !validPart(row.Name) || (!row.Dir && len(row.Hash) != 39) {
				if err := decoder.Skip(); err != nil {
					return nil, err
				}
				depth--
				continue
			}
			parent := dirs[len(dirs)-1]
			next := path.Join(parent, row.Name)
			entries++
			if entries > 250000 || len(next) > 4096 || depth > 128 {
				return nil, fmt.Errorf("Liste de fichiers trop grande")
			}
			index[parent] = append(index[parent], row)
			if row.Dir {
				dirs = append(dirs, next)
				index[next] = nil
			}
		case xml.EndElement:
			if t.Name.Local == "Directory" && depth == len(dirs) && len(dirs) > 1 {
				dirs = dirs[:len(dirs)-1]
			}
			depth--
		}
	}
	if !root || depth != 0 {
		return nil, fmt.Errorf("Liste incomplète")
	}
	for _, rows := range index {
		sort.SliceStable(rows, func(i, j int) bool {
			if rows[i].Dir != rows[j].Dir {
				return rows[i].Dir
			}
			return strings.ToLower(rows[i].Name) < strings.ToLower(rows[j].Name)
		})
	}
	return index, nil
}
func (d *dcNetwork) page(peer, folder string, offset int) error {
	rows, ok := d.room.index[folder]
	if !ok {
		return fmt.Errorf("Dossier inconnu")
	}
	if offset < 0 || offset > len(rows) {
		return fmt.Errorf("Page inconnue")
	}
	end := offset + 80
	if end > len(rows) {
		end = len(rows)
	}
	send(event{Type: "folder", Peer: peer, Path: folder, Offset: offset, Total: len(rows), Rows: rows[offset:end]})
	return nil
}
func (d *dcNetwork) browse(c command) error {
	p := d.client.Peers()[c.Peer]
	if c.Peer == d.nickname {
		return fmt.Errorf("C’est ton propre partage. Tu peux le consulter dans Gérer les copies partagées.")
	}
	if p == nil {
		return fmt.Errorf("Cet utilisateur a quitté le hub")
	}
	folder := c.Folder
	if folder == "" {
		folder = "/"
	}
	if p == d.room.owner && d.room.index != nil && !c.Refresh {
		return d.page(c.Peer, folder, c.Offset)
	}
	if folder != "/" || c.Offset != 0 {
		return fmt.Errorf("Rouvre la racine du partage")
	}
	for _, req := range d.room.lists {
		if req.peer == p && req.serial == d.room.serial {
			return nil
		}
	}
	if len(d.room.lists) >= 3 {
		return fmt.Errorf("Trois listes en cours de réception")
	}
	file := stage()
	v, err := d.client.DownloadFileList(p, file)
	if err != nil {
		return err
	}
	d.room.serial++
	d.room.index = nil
	d.room.tried[p] = d.room.serial
	d.room.owner = p
	d.room.lists[v] = listRequest{p, file, d.room.serial}
	send(event{Type: "listwait", Peer: c.Peer})
	return nil
}
func (d *dcNetwork) finishList(v *dctk.Download, success bool) bool {
	req, ok := d.room.lists[v]
	if !ok {
		return false
	}
	delete(d.room.lists, v)
	if !success {
		os.Remove(req.file)
		os.Remove(req.file + ".tmp")
		if req.serial == d.room.serial {
			detail := "Le transfert de liste a été interrompu."
			if cause := v.Failure(); cause != nil {
				detail = cause.Error()
			}
			if d.passive && d.adc && !req.peer.TCP4 && !req.peer.TCP6 {
				detail += " Le téléphone est en mode passif et le membre n’annonce aucun port entrant."
			}
			send(event{Type: "listfail", Peer: req.peer.Nick, Detail: detail})
			if d.room.finding {
				d.nextList()
			}
		}
		return true
	}
	go func() {
		var index directoryIndex
		f, err := os.Open(req.file)
		if err == nil {
			index, err = parseIndex(f)
			f.Close()
		}
		os.Remove(req.file)
		d.client.Safe(func() {
			if req.serial != d.room.serial {
				return
			}
			if err != nil {
				send(event{Type: "listfail", Peer: req.peer.Nick, Detail: err.Error()})
				if d.room.finding {
					d.nextList()
				}
				return
			}
			if d.room.finding && len(index["/"]) == 0 {
				d.nextList()
				return
			}
			if d.room.finding {
				d.room.finding = false
				d.room.candidates = nil
				send(event{Type: "findend"})
			}
			if d.client.Peers()[req.peer.Nick] == req.peer {
				d.room.verified[req.peer] = true
			}
			d.room.index = index
			_ = d.page(req.peer.Nick, "/", 0)
		})
	}()
	return true
}
func (d *dcNetwork) fileFromList(c command) error {
	p := d.client.Peers()[c.Peer]
	if p == nil || p != d.room.owner {
		return fmt.Errorf("Rouvre la liste du membre")
	}
	for _, row := range d.room.index[c.Folder] {
		if !row.Dir && row.Hash == c.ID && row.Name == c.Name {
			hash, err := tiger.HashFromBase32(row.Hash)
			if err != nil {
				return err
			}
			return d.receive(p, hash, row.Name, row.Size)
		}
	}
	return fmt.Errorf("Fichier absent de ce dossier")
}
func (d *dcNetwork) receive(p *dctk.Peer, hash tiger.Hash, name string, size uint64) error {
	id := p.Nick + ":" + hash.String()
	for _, f := range d.files {
		if f.id == id {
			return fmt.Errorf("Ce fichier est déjà en file")
		}
	}
	dst := stage()
	v, err := d.client.DownloadFile(dctk.DownloadConf{Peer: p, TTH: hash, SavePath: dst})
	if err != nil {
		return err
	}
	d.files[v] = dcFile{id, name, dst, size}
	send(event{Type: "queued", ID: id, Name: name, Size: size, Peer: p.Nick})
	return nil
}
