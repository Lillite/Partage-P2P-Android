package protoadc

import (
	"github.com/aler9/dctk/pkg/log"
	"io"
	"net"
	"testing"
	"time"
)

func TestHubKeepAliveWire(t *testing.T) {
	local, remote := net.Pipe()
	defer remote.Close()
	conn := NewConn(log.LevelError, "h", local, false, false)
	defer conn.Close()
	conn.Write(&AdcKeepAlive{})
	remote.SetReadDeadline(time.Now().Add(time.Second))
	var b [1]byte
	if _, err := io.ReadFull(remote, b[:]); err != nil || b[0] != '\n' {
		t.Fatalf("trame de maintien %q, erreur %v", b, err)
	}
}
