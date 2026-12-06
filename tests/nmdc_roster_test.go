package protonmdc

import (
	"github.com/aler9/dctk/pkg/log"
	"github.com/aler9/go-dc/nmdc"
	"io"
	"net"
	"testing"
	"time"
)

func TestLegacyRoster(t *testing.T) {
	local, remote := net.Pipe()
	defer remote.Close()
	conn := NewConn(log.LevelError, "h", local, false, false)
	defer conn.Close()
	local.SetReadDeadline(time.Now().Add(2 * time.Second))
	go io.WriteString(remote, "$MyINFO $ALL Archive \xca\xee\xe3\xe4\xe0$P$50A$$12345$|$Hello Telephone|")
	message, err := conn.Read()
	if err != nil {
		t.Fatal(err)
	}
	user, ok := message.(*nmdc.MyINFO)
	if !ok || user.Name != "Archive" || user.ShareSize != 12345 {
		t.Fatalf("profil %v", message)
	}
	next, err := conn.Read()
	if _, ok := next.(*nmdc.Hello); !ok || err != nil {
		t.Fatalf("suite du salon %v %v", next, err)
	}
}
