// Compiled into dctk by native/build.py.
package dctk

import (
	"context"
	"fmt"
	"net"
	"time"
)

// Android supplies addresses from its active network, including VPN/private DNS
// and DNS64. Preserve the original hostname on the client for TLS validation.
func (h *hubConn) dialHub() (net.Conn, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	go func() {
		select {
		case <-h.terminate:
			cancel()
		case <-ctx.Done():
		}
	}()
	ips := h.client.conf.HubAddresses
	if len(ips) == 0 {
		var err error
		ips, err = net.DefaultResolver.LookupHost(ctx, h.client.hubHostname)
		if err != nil {
			return nil, fmt.Errorf("Résolution DNS de %s : %w", h.client.hubHostname, err)
		}
	}
	var last error
	deadline, _ := ctx.Deadline()
	for i, ip := range ips {
		if ctx.Err() != nil {
			break
		}
		addr := net.JoinHostPort(ip, fmt.Sprint(h.client.hubPort))
		budget := time.Until(deadline) / time.Duration(len(ips)-i)
		conn, err := (&net.Dialer{Timeout: budget}).DialContext(ctx, "tcp", addr)
		if err == nil {
			h.client.hubSolvedIP = ip
			return conn, nil
		}
		last = err
	}
	if last == nil {
		last = ctx.Err()
	}
	return nil, fmt.Errorf("Connexion TCP impossible vers %s (port %d) : %v", h.client.hubHostname, h.client.hubPort, last)
}
