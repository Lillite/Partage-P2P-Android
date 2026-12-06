// Independent ADC uploader for the IPv6/mutual TLS interoperation test.
package main

import (
	"bufio"
	"bytes"
	"crypto/sha256"
	"crypto/tls"
	"encoding/base32"
	"fmt"
	"net"
	"os"
	"strings"
	"time"
)

func main() {
	cert, err := tls.LoadX509KeyPair(os.Args[1], os.Args[2])
	check(err)
	ln, err := tls.Listen("tcp6", "[::1]:0", &tls.Config{Certificates: []tls.Certificate{cert}, ClientAuth: tls.RequireAnyClientCert, MinVersion: tls.VersionTLS12})
	check(err)
	defer ln.Close()
	fmt.Println(ln.Addr().(*net.TCPAddr).Port)
	c, err := ln.Accept()
	check(err)
	defer c.Close()
	check(c.SetDeadline(time.Now().Add(12 * time.Second)))
	tc := c.(*tls.Conn)
	check(tc.Handshake())
	remote := tc.ConnectionState().PeerCertificates[0]
	hash := sha256.Sum256(remote.Raw)
	kp := "SHA256/" + base32.StdEncoding.WithPadding(base32.NoPadding).EncodeToString(hash[:])
	if kp != os.Args[4] || remote.Subject.CommonName != os.Args[5] {
		panic("peer certificate identity mismatch")
	}
	r := bufio.NewReader(c)
	line, err := r.ReadString('\n')
	check(err)
	if !strings.HasPrefix(line, "CSUP ") {
		panic(line)
	}
	_, err = fmt.Fprintln(c, "CSUP ADBASE ADTIGR")
	check(err)
	line, err = r.ReadString('\n')
	check(err)
	if !strings.Contains(line, "ID"+os.Args[5]) {
		panic("unexpected client ID")
	}
	_, err = fmt.Fprintln(c, "CINF ID"+os.Args[6])
	check(err)
	line, err = r.ReadString('\n')
	check(err)
	if strings.TrimSpace(line) != "CGET file files.xml.bz2 0 -1" {
		panic(line)
	}
	data, err := os.ReadFile(os.Args[3])
	check(err)
	var b bytes.Buffer
	fmt.Fprintf(&b, "CSND file files.xml.bz2 0 %d\n", len(data))
	b.Write(data)
	_, err = b.WriteTo(c)
	check(err)
}
func check(err error) {
	if err != nil {
		panic(err)
	}
}
