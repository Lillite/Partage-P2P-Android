package main

import (
	"github.com/aler9/dctk"
	"github.com/aler9/dctk/pkg/log"
	"os"
)

func main() {
	p, e := dctk.NewClient(dctk.ClientConf{HubURL: os.Args[1], Nick: "TemoinPartage", IP: "127.0.0.1", HubManualConnect: true, TCPPort: 42841, UDPPort: 42841, TLSPort: 42842, LogLevel: log.LevelInfo})
	if e != nil {
		panic(e)
	}
	p.OnInitialized = func() { p.ShareAdd("temoin", os.Args[2]) }
	p.OnShareIndexed = func() { p.HubConnect() }
	p.Run()
}
