// Partageur et tracker WebTorrent des essais de la candidate (VE-16), sur la machine qui porte l'émulateur.
// Usage : node partageur.mjs <fichier> <adresse de la machine>
// Écrit <fichier>.magnet, dont le seul tracker est un WebSocket : l'appli ne peut joindre ce partageur qu'en WebRTC.
import { renameSync, writeFileSync } from 'node:fs'
import { basename } from 'node:path'
import { Server } from 'bittorrent-tracker'
import WebTorrent from 'webtorrent'

const [fichier, machine] = process.argv.slice(2)
const PORT = 8765
const tracker = new Server({ udp: false, http: false, ws: true, stats: false })
tracker.on('error', e => console.log('tracker', e.message))
tracker.on('warning', e => console.log('tracker', e.message))
tracker.on('start', a => console.log('annonce', a))
tracker.listen(PORT, '0.0.0.0', () => {
  const client = new WebTorrent({ dht: false, lsd: false, utp: false, natUpnp: false, natPmp: false, tracker: { rtcConfig: { iceServers: [] } } })
  client.on('error', e => console.log('client', e.message))
  const annonce = `ws://${machine}:${PORT}/`
  client.seed(fichier, { announceList: [[annonce]], private: false }, t => {
    writeFileSync(`${fichier}.magnet.tmp`, `magnet:?xt=urn:btih:${t.infoHash}&dn=${basename(fichier)}&tr=${encodeURIComponent(annonce)}`)
    renameSync(`${fichier}.magnet.tmp`, `${fichier}.magnet`)
    t.on('wire', w => console.log('pair', w.type, w.remoteAddress ?? ''))
    setInterval(() => console.log(new Date().toISOString(), 'pairs', t.numPeers, 'envoyé', t.uploaded >> 20, 'Mo'), 20000)
  })
})
