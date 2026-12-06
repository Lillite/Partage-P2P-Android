package main

import (
	"bufio"
	"bytes"
	"context"
	"crypto/rand"
	"crypto/sha1"
	"encoding/base32"
	"encoding/binary"
	"fmt"
	"github.com/aler9/dctk/pkg/tiger"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"path"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"
)

var le = binary.LittleEndian
var b32 = base32.StdEncoding.WithPadding(base32.NoPadding)
var shaURN = regexp.MustCompile("(?i)urn:(?:sha1|bitprint):([A-Z2-7]{32})")

type gHit struct {
	name, peer, url, hash, tree string
	size                        uint64
}
type gSession struct {
	proto      string
	conn       net.Conn
	rd         *bufio.Reader
	writes, mu sync.Mutex
	sid        [16]byte
	id         [16]byte
	hits       map[string]gHit
	busy       map[string]bool
	ctx        context.Context
	cancel     context.CancelFunc
	privateHub bool
}

func usable(ip net.IP) bool {
	return ip.IsGlobalUnicast() && !ip.IsPrivate() && !ip.IsLinkLocalUnicast() && !ip.IsLoopback() && !(ip.To4() != nil && ip.To4()[0] == 100 && ip.To4()[1]&192 == 64)
}
func discover(addr, protocol string) ([]string, error) {
	if !strings.HasPrefix(addr, "https://") {
		return []string{addr}, nil
	}
	u, e := url.Parse(addr)
	if e != nil {
		return nil, e
	}
	v := u.Query()
	v.Set("get", "1")
	v.Set("client", "PTGP")
	v.Set("version", "0.2")
	netname := "gnutella"
	if protocol == "g2" {
		netname = "gnutella2"
	}
	v.Set("net", netname)
	u.RawQuery = v.Encode()
	client := http.Client{Timeout: 12 * time.Second}
	resp, e := client.Get(u.String())
	if e != nil {
		return nil, e
	}
	defer resp.Body.Close()
	var peers []string
	seen := map[string]bool{}
	sc := bufio.NewScanner(io.LimitReader(resp.Body, 65536))
	for sc.Scan() {
		a := strings.Split(sc.Text(), "|")
		if len(a) < 2 || !strings.EqualFold(a[0], "h") {
			continue
		}
		host, port, e := net.SplitHostPort(a[1])
		n, _ := strconv.Atoi(port)
		if e == nil && usable(net.ParseIP(host)) && n > 0 && n <= 65535 && !seen[a[1]] {
			seen[a[1]] = true
			peers = append(peers, a[1])
			if len(peers) == 32 {
				break
			}
		}
	}
	if len(peers) == 0 {
		return nil, fmt.Errorf("Le cache ne fournit aucun pair pour %s", netname)
	}
	return peers, nil
}
func openGnutella(c command) (network, error) {
	addresses, e := discover(c.Address, c.Network)
	if c.Address == "https://skulls.gwc.dyslexicfish.net/skulls.php" || c.Address == "https://www.rock.gwc.dyslexicfish.net/" {
		addresses = append(addresses, publicSeeds[c.Network]...)
	}
	if len(addresses) == 0 {
		return nil, e
	}
	seen := map[string]bool{}
	var last error
	for _, a := range addresses {
		if seen[a] {
			continue
		}
		seen[a] = true
		g, e := gHandshake(c.Network, a)
		if e == nil {
			return g, nil
		}
		last = e
	}
	return nil, last
}
func gHandshake(proto, address string) (*gSession, error) {
	c, e := net.DialTimeout("tcp", address, 4*time.Second)
	if e != nil {
		return nil, e
	}
	ok := false
	defer func() {
		if !ok {
			c.Close()
		}
	}()
	c.SetDeadline(time.Now().Add(8 * time.Second))
	content := ""
	if proto == "g2" {
		content = "Accept: application/x-gnutella2\r\n"
	}
	fmt.Fprintf(c, "GNUTELLA CONNECT/0.6\r\nUser-Agent: PartageP2P/0.2.0\r\nX-Ultrapeer: False\r\nX-Query-Routing: 0.1\r\n%s\r\n", content)
	rd := bufio.NewReader(c)
	first, e := rd.ReadSlice('\n')
	if e != nil || !strings.HasPrefix(string(first), "GNUTELLA/0.6 200") {
		return nil, fmt.Errorf("Le pair n’a pas accepté la connexion Gnutella")
	}
	ct := ""
	for i := 0; ; i++ {
		if i >= 64 {
			return nil, fmt.Errorf("En-têtes trop longs")
		}
		line, e := rd.ReadSlice('\n')
		if e != nil {
			return nil, e
		}
		s := strings.TrimSpace(string(line))
		if s == "" {
			break
		}
		if k, v, yes := strings.Cut(s, ":"); yes && strings.EqualFold(k, "Content-Type") {
			ct = strings.ToLower(v)
		}
	}
	content = ""
	if proto == "g2" {
		if !strings.Contains(ct, "application/x-gnutella2") {
			return nil, fmt.Errorf("Ce serveur ne parle pas G2")
		}
		content = "Content-Type: application/x-gnutella2\r\n"
	}
	if _, e = fmt.Fprintf(c, "GNUTELLA/0.6 200 OK\r\n%s\r\n", content); e != nil {
		return nil, e
	}
	c.SetDeadline(time.Time{})
	ctx, cancel := context.WithCancel(context.Background())
	g := &gSession{proto: proto, conn: c, rd: rd, ctx: ctx, cancel: cancel, hits: map[string]gHit{}, busy: map[string]bool{}, privateHub: !usable(c.RemoteAddr().(*net.TCPAddr).IP)}
	rand.Read(g.sid[:])
	ok = true
	if proto == "g2" {
		g.write(packet("LNI", nil, packet("GU", g.sid[:]), packet("V", []byte("PTGP"))))
	}
	send(event{Type: "connected", Detail: address})
	go func() {
		e := g.read()
		if ctx.Err() == nil {
			report(e)
			send(event{Type: "disconnected", Detail: "Connexion Gnutella fermée"})
		}
		g.close()
	}()
	return g, nil
}
func (g *gSession) write(b []byte) error {
	g.writes.Lock()
	defer g.writes.Unlock()
	g.conn.SetWriteDeadline(time.Now().Add(10 * time.Second))
	_, e := g.conn.Write(b)
	return e
}
func (g *gSession) close() { g.cancel(); g.conn.Close() }
func (g *gSession) command(c command) error {
	g.mu.Lock()
	defer g.mu.Unlock()
	switch c.Op {
	case "search":
		rand.Read(g.id[:])
		g.hits = map[string]gHit{}
		if g.proto == "g1" {
			return g.write(g1packet(g.id, 0x80, 5, append(append([]byte{0, 0}, []byte(c.Query)...), 0)))
		}
		return g.write(packet("Q2", g.id[:], packet("DN", []byte(c.Query))))
	case "get":
		h, ok := g.hits[c.ID]
		if !ok || g.busy[c.ID] {
			return fmt.Errorf("Résultat indisponible ou déjà en file")
		}
		g.busy[c.ID] = true
		send(event{Type: "queued", ID: c.ID, Name: h.name})
		go func() { e := g.download(c.ID, h); g.mu.Lock(); delete(g.busy, c.ID); g.mu.Unlock(); report(e) }()
	}
	return nil
}
func (g *gSession) add(h gHit) {
	if len(g.hits) >= 500 || h.name == "" || h.size > 1<<42 {
		return
	}
	host, port, e := net.SplitHostPort(h.peer)
	if e != nil || port == "0" {
		return
	}
	ip := net.ParseIP(host)
	if ip == nil || ip.IsUnspecified() || ip.IsMulticast() || ip.IsLinkLocalUnicast() || (!g.privateHub && !usable(ip)) {
		return
	}
	h.name = path.Base(strings.ReplaceAll(h.name, "\\", "/"))
	id := h.peer + "|" + h.url
	if _, ok := g.hits[id]; ok {
		return
	}
	g.hits[id] = h
	send(event{Type: "hit", ID: id, Name: h.name, Size: h.size, Peer: h.peer})
}
func (g *gSession) download(id string, h gHit) error {
	dst := stage()
	keep := false
	defer func() {
		if !keep {
			os.Remove(dst)
		}
	}()
	ctx, cancel := context.WithCancel(g.ctx)
	defer cancel()
	req, e := http.NewRequestWithContext(ctx, "GET", "http://"+h.peer+h.url, nil)
	if e != nil {
		return e
	}
	req.Header.Set("User-Agent", "PartageP2P/0.2.0")
	req.Header.Set("Accept-Encoding", "identity")
	transport := &http.Transport{DialContext: (&net.Dialer{Timeout: 12 * time.Second}).DialContext, ResponseHeaderTimeout: 24 * time.Second, DisableKeepAlives: true}
	client := http.Client{Transport: transport, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	res, e := client.Do(req)
	if e != nil {
		return e
	}
	defer res.Body.Close()
	if res.StatusCode != 200 {
		return fmt.Errorf("Le pair a répondu HTTP %d", res.StatusCode)
	}
	if res.ContentLength >= 0 && uint64(res.ContentLength) != h.size {
		return fmt.Errorf("Taille annoncée incohérente")
	}
	out, e := os.OpenFile(dst, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
	if e != nil {
		return e
	}
	hash := sha1.New()
	written, e := io.Copy(io.MultiWriter(out, hash), io.LimitReader(res.Body, int64(h.size)+1))
	closeErr := out.Close()
	if e != nil {
		return e
	}
	if closeErr != nil {
		return closeErr
	}
	if uint64(written) != h.size {
		return fmt.Errorf("Transfert incomplet")
	}
	if h.hash != "" && !strings.EqualFold(b32.EncodeToString(hash.Sum(nil)), h.hash) {
		return fmt.Errorf("Empreinte SHA-1 incorrecte")
	}
	if h.tree != "" {
		t, e := tiger.HashFromFile(dst)
		if e != nil || !strings.EqualFold(t.String(), h.tree) {
			return fmt.Errorf("Empreinte TTH incorrecte")
		}
	}
	keep = true
	send(event{Type: "file", ID: id, Name: h.name, Size: h.size, Path: dst})
	return nil
}
func g1packet(id [16]byte, op, ttl byte, b []byte) []byte {
	h := make([]byte, 23)
	copy(h, id[:])
	h[16] = op
	h[17] = ttl
	le.PutUint32(h[19:], uint32(len(b)))
	return append(h, b...)
}
func (g *gSession) read() error {
	for {
		if g.proto == "g2" {
			p, e := readG2(g.rd, 0)
			if e != nil {
				return e
			}
			if p.name == "PI" {
				g.write(packet("PO", nil))
			}
			if p.name == "QH2" {
				g.mu.Lock()
				g.hits2(p)
				g.mu.Unlock()
			}
			continue
		}
		var h [23]byte
		if _, e := io.ReadFull(g.rd, h[:]); e != nil {
			return e
		}
		n := le.Uint32(h[19:])
		if n > 2<<20 {
			return fmt.Errorf("Message Gnutella trop grand")
		}
		b := make([]byte, n)
		if _, e := io.ReadFull(g.rd, b); e != nil {
			return e
		}
		if h[16] == 0 {
			var id [16]byte
			copy(id[:], h[:16])
			g.write(g1packet(id, 1, 1, make([]byte, 14)))
		}
		if h[16] == 0x81 {
			g.mu.Lock()
			if bytes.Equal(h[:16], g.id[:]) {
				g.hits1(b)
			}
			g.mu.Unlock()
		}
	}
}
func (g *gSession) hits1(b []byte) {
	if len(b) < 27 {
		return
	}
	peer := net.JoinHostPort(net.IP(b[3:7]).String(), strconv.Itoa(int(le.Uint16(b[1:3]))))
	r := b[11 : len(b)-16]
	for i := 0; i < int(b[0]) && len(r) >= 10; i++ {
		idx := le.Uint32(r)
		size := le.Uint32(r[4:])
		r = r[8:]
		n := bytes.IndexByte(r, 0)
		if n < 0 {
			return
		}
		name := string(r[:n])
		r = r[n+1:]
		n = bytes.IndexByte(r, 0)
		if n < 0 {
			return
		}
		ext := r[:n]
		r = r[n+1:]
		hash := ""
		if m := shaURN.FindSubmatch(ext); len(m) > 0 {
			hash = string(m[1])
		}
		g.add(gHit{name: name, peer: peer, url: "/get/" + strconv.FormatUint(uint64(idx), 10) + "/" + url.PathEscape(name), hash: hash, size: uint64(size)})
	}
}

type gNode struct {
	name     string
	data     []byte
	children []gNode
	big      bool
}

func packet(n string, raw []byte, children ...[]byte) []byte {
	var b []byte
	for _, c := range children {
		b = append(b, c...)
	}
	f := byte((len(n) - 1) << 3)
	if len(children) > 0 {
		f |= 4
		if len(raw) > 0 {
			b = append(b, 0)
		}
	}
	b = append(b, raw...)
	var l []byte
	for i := len(b); i != 0; i >>= 8 {
		l = append(l, byte(i))
	}
	f |= byte(len(l) << 6)
	h := append([]byte{f}, l...)
	h = append(h, n...)
	return append(h, b...)
}
func number(b []byte, big bool) uint64 {
	var n uint64
	for i := range b {
		j := len(b) - 1 - i
		if big {
			j = i
		}
		n = n<<8 | uint64(b[j])
	}
	return n
}
func readG2(r io.Reader, depth int) (gNode, error) {
	var p gNode
	var ctrl [1]byte
	if _, e := io.ReadFull(r, ctrl[:]); e != nil {
		return p, e
	}
	c := ctrl[0]
	if c == 0 {
		return p, nil
	}
	if depth > 8 {
		return p, fmt.Errorf("Profondeur G2")
	}
	ln := int(c >> 6)
	nn := int((c>>3)&7) + 1
	head := make([]byte, ln+nn)
	if _, e := io.ReadFull(r, head); e != nil {
		return p, e
	}
	p.name = string(head[ln:])
	p.big = c&2 != 0
	l := number(head[:ln], p.big)
	if l > 2<<20 {
		return p, fmt.Errorf("Taille G2")
	}
	b := make([]byte, l)
	if _, e := io.ReadFull(r, b); e != nil {
		return p, e
	}
	if c&4 == 0 {
		p.data = b
		return p, nil
	}
	br := bytes.NewReader(b)
	for br.Len() > 0 {
		child, e := readG2(br, depth+1)
		if e != nil {
			return p, e
		}
		if child.name == "" {
			break
		}
		if len(p.children) >= 1024 {
			return p, fmt.Errorf("Trop de champs G2")
		}
		p.children = append(p.children, child)
	}
	p.data = b[len(b)-br.Len():]
	return p, nil
}
func (p gNode) child(key string) gNode {
	for _, c := range p.children {
		if c.name == key {
			return c
		}
	}
	return gNode{}
}
func (g *gSession) hits2(p gNode) {
	if len(p.data) != 17 || !bytes.Equal(p.data[1:], g.id[:]) {
		return
	}
	na := p.child("NA")
	if len(na.data) != 6 {
		return
	}
	peer := net.JoinHostPort(net.IP(na.data[:4]).String(), strconv.Itoa(int(number(na.data[4:], na.big))))
	for _, hit := range p.children {
		if hit.name != "H" {
			continue
		}
		dn := hit.child("DN")
		sz := hit.child("SZ")
		h := gHit{peer: peer}
		if len(sz.data) == 4 || len(sz.data) == 8 {
			h.size = number(sz.data, sz.big)
		} else if len(dn.data) >= 4 {
			h.size = number(dn.data[:4], dn.big)
			dn.data = dn.data[4:]
		} else {
			continue
		}
		h.name = string(dn.data)
		for _, u := range hit.children {
			if u.name != "URN" {
				continue
			}
			t, b, ok := bytes.Cut(u.data, []byte{0})
			if !ok {
				continue
			}
			switch string(t) {
			case "sha1":
				if len(b) == 20 {
					h.hash = b32.EncodeToString(b)
				}
			case "bp", "bitprint":
				if len(b) == 44 {
					h.hash = b32.EncodeToString(b[:20])
					h.tree = b32.EncodeToString(b[20:])
				}
			case "ttr", "tree:tiger":
				if len(b) == 24 {
					h.tree = b32.EncodeToString(b)
				}
			}
		}
		if h.hash != "" {
			h.url = "/uri-res/N2R?urn:sha1:" + h.hash
		} else if h.tree != "" {
			h.url = "/uri-res/N2R?urn:tree:tiger/:" + h.tree
		} else {
			continue
		}
		g.add(h)
	}
}
