// The app talks to this per-session worker over inherited pipes. There is no control port.
package main

import (
	"bufio"
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

type command struct {
	Op, Network, Address, Nick, Password, Query, ID, PID, PublicIP, Share string
	HubIPs                                                                []string
	Port, Offset                                                          int
	Peer, Folder, Name, Message                                           string
	Refresh                                                               bool
}
type event struct {
	Rows   []roomEntry `json:"rows,omitempty"`
	Offset int         `json:"offset,omitempty"`
	Total  int         `json:"total,omitempty"`
	Mode   string      `json:"mode,omitempty"`
	Role   string      `json:"role,omitempty"`
	Type   string      `json:"type"`
	ID     string      `json:"id,omitempty"`
	Name   string      `json:"name,omitempty"`
	Detail string      `json:"detail,omitempty"`
	Peer   string      `json:"peer,omitempty"`
	Size   uint64      `json:"size,omitempty"`
	Path   string      `json:"path,omitempty"`
}

var output sync.Mutex

func send(e event) { output.Lock(); defer output.Unlock(); _ = json.NewEncoder(os.Stdout).Encode(e) }
func report(e error) {
	if e != nil {
		send(event{Type: "error", Detail: e.Error()})
	}
}
func ident() string {
	var b [16]byte
	if _, e := rand.Read(b[:]); e != nil {
		panic(e)
	}
	return hex.EncodeToString(b[:])
}
func stage() string { return filepath.Join(os.Args[1], ident()+".part") }

type network interface {
	command(command) error
	close()
}

func main() {
	if len(os.Args) != 2 {
		return
	}
	if ips := strings.Fields(os.Getenv("PARTAGE_DNS")); len(ips) > 0 {
		net.DefaultResolver = &net.Resolver{PreferGo: true, Dial: func(ctx context.Context, n, address string) (net.Conn, error) {
			var last error
			for _, ip := range ips {
				if net.ParseIP(ip) == nil {
					continue
				}
				c, e := (&net.Dialer{Timeout: 3 * time.Second}).DialContext(ctx, n, net.JoinHostPort(ip, "53"))
				if e == nil {
					return c, nil
				}
				last = e
			}
			if last == nil {
				last = fmt.Errorf("DNS indisponible")
			}
			return nil, last
		}}
	}
	var session network
	scan := bufio.NewScanner(os.Stdin)
	scan.Buffer(make([]byte, 4096), 65536)
	for scan.Scan() {
		var c command
		if e := json.Unmarshal(scan.Bytes(), &c); e != nil {
			report(e)
			continue
		}
		if c.Op == "open" && session == nil {
			var e error
			switch c.Network {
			case "dc":
				session, e = openDC(c)
			case "g1", "g2":
				session, e = openGnutella(c)
			case "soul":
				session, e = openSoul(c)
			default:
				e = fmt.Errorf("Réseau inconnu")
			}
			if e != nil {
				report(e)
				return
			}
			continue
		}
		if c.Op == "stop" {
			break
		}
		if session != nil {
			report(session.command(c))
		}
	}
	if session != nil {
		session.close()
	}
}
