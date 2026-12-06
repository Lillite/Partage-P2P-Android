"""Update the dated public eD2k snapshot and the curated first-run seed list."""
import argparse
import csv
import html
import ipaddress
import json
import re
import struct
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PANEL = 'https://www.emule.co.uk/servidores/servidores-emule.html'
DIRECTORIES = {
    'eMule-Security': 'https://emule-security.org/serverlist',
    'Shortypower': 'https://www.shortypower.org/',
    'Gruk': 'https://www.gruk.org/list.php',
}
STATES = {'responding': 'Réponse UDP eD2k', 'tcp_only': 'TCP seul', 'no_response': 'Sans réponse'}

def read_page(url, local):
    if local:
        return local.read_text(encoding='utf-8', errors='replace')
    with urllib.request.urlopen(url, timeout=30) as reply:
        data = reply.read(2_000_001)
    if len(data) > 2_000_000:
        raise ValueError('Réponse trop longue')
    return data.decode('utf-8', errors='replace')

def encode_met(rows):
    data = bytearray(b'\xe0' + struct.pack('<I', len(rows)))
    for row in rows:
        name = row['nom'].encode('utf-8')
        data += ipaddress.IPv4Address(row['ip']).packed
        data += struct.pack('<HI', row['port'], 1)
        data += b'\x02\x01\x00\x01' + struct.pack('<H', len(name)) + name
    return bytes(data)

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--cached-html', type=Path, help='Répertoire contenant status, security, shorty et gruk au format .html')
    args = parser.parse_args()
    def load(url, name):
        return read_page(url, args.cached_html / (name + '.html') if args.cached_html else None)
    panel = load(PANEL, 'status')
    marker = re.search(r'<script\b[^>]*\bid="native-server-snapshot"[^>]*>(.*?)</script>', panel, re.S)
    if not marker:
        raise ValueError('Relevé absent')
    snapshot = json.loads(marker[1])
    if snapshot['schema_version'] != 1 or not snapshot['servers']:
        raise ValueError('Format de relevé inconnu')
    listings = {}
    aliases = {}
    for (name, url), cached in zip(DIRECTORIES.items(), ['security', 'shorty', 'gruk']):
        page = html.unescape(re.sub(r'<!--.*?-->', '', load(url, cached), flags=re.S))
        if name == 'Gruk':
            for tr in re.findall(r'<tr\b.*?</tr>', page, re.S | re.I):
                cells = re.findall(r'<td\b[^>]*>(.*?)</td>', tr, re.S | re.I)
                if len(cells) >= 4:
                    link = re.search(r'ed2k://\|server\|(.*?)\|(\d+)\|', cells[1], re.I)
                    if link:
                        aliases[(link[1],int(link[2]))] = ' '.join(html.unescape(re.sub('<[^>]*>', '', cells[3])).split())
        pair = r'(\d{1,3}(?:\.\d{1,3}){3})'
        ids = re.findall(pair + r':(\d{1,5})(?!\d)', re.sub('<[^>]+>', ' ', page))
        ids += re.findall(r'ed2k://\|server\|' + pair + r'\|(\d{1,5})\|', page, re.I)
        listings[name] = {(str(ipaddress.IPv4Address(ip)), int(port)) for ip, port in ids if 0 < int(port) <= 65535}
        if not listings[name]:
            raise ValueError('Annuaire illisible : ' + name)
    rows, seen = [], set()
    for server in snapshot['servers']:
        endpoint = (str(ipaddress.IPv4Address(server['ip'])), int(server['port']))
        if endpoint in seen or not 1 <= endpoint[1] <= 65535:
            raise ValueError('Adresse répétée ou port invalide')
        seen.add(endpoint)
        name = server['name']
        if name.startswith('eD2K server') and endpoint in aliases:
            name = aliases[endpoint]
        rows.append(dict(nom=name, ip=endpoint[0], port=endpoint[1], etat=STATES[server['status']],
                         controle_utc=server['last_checked_at'], dernier_udp_utc=server.get('last_success_at') or '',
                         annuaires=', '.join(name for name, listing in listings.items() if endpoint in listing)))
    for ip, port in sorted(set.union(*listings.values()) - seen):
        rows.append(dict(nom=aliases.get((ip,port),''),ip=ip,port=port,etat='Annuaire seul',controle_utc='',dernier_udp_utc='',
                         annuaires=', '.join(k for k,v in listings.items() if (ip,port) in v)))
    assets = ROOT / 'android/assets'
    with (ROOT/'docs/serveurs-emule.csv').open('w', newline='', encoding='utf-8-sig') as file:
        writer = csv.DictWriter(file, fieldnames=rows[0].keys()); writer.writeheader()
        for row in rows:
            writer.writerow({k: "'"+v if isinstance(v,str) and v.startswith(('=', '+', '-', '@', '\t', '\r')) else v for k,v in row.items()})
    (assets/'serveurs.json').write_text(json.dumps({'date': snapshot['generated_at'], 'serveurs': rows}, ensure_ascii=False, indent=2)+'\n')
    seeds = [r for r in rows if r['etat'] == STATES['responding'] and 'eMule-Security' in r['annuaires']]
    if not seeds:
        raise ValueError('Aucune amorce recoupée')
    # The binary is generated from JSON during Android preparation, too.
    (assets/'amorce.met').write_bytes(encode_met(seeds))
    (ROOT/'docs/serveurs-udp.met').write_bytes(encode_met([r for r in rows if r['etat']==STATES['responding']]))
    summary = ['# Serveurs publics eMule', '', 'Instantané publié le '+snapshot['generated_at']+' (UTC). Le port indiqué est le port de connexion à ajouter au client. Les tests de statut UDP sont ceux de la sonde publique. Une connexion TCP seule ne valide pas le protocole. Une absence de réponse vaut pour cet instant et ce point de mesure.', '',
               'Les mentions d’annuaire proviennent des pages consultées séparément. Les noms peuvent changer ou être repris sur une autre adresse. Le nombre de fichiers d’un serveur n’identifie ni les copies complètes ni leurs propriétaires. Kad fonctionne avec ses propres contacts.', '',
               'Sources : [mesures eMule.co.uk]('+PANEL+'), '+', '.join('['+k+']('+v+')' for k,v in DIRECTORIES.items())+'.', '',
               '[CSV avec heures par adresse](serveurs-emule.csv) · [Liste server.met des réponses UDP](serveurs-udp.met)', '']
    for state in [*STATES.values(), 'Annuaire seul']:
        group=[r for r in rows if r['etat']==state]
        summary += ['## '+state+' ('+str(len(group))+')', '', '| Nom annoncé | Adresse | Annuaires recoupés |', '|---|---|---|']
        for r in group:
            title=r['nom'].replace('|',' ').replace('\n',' ') or 'Nom inconnu'
            summary.append('| '+title+' | `'+r['ip']+':'+str(r['port'])+'` | '+(r['annuaires'] or 'Sonde publique')+' |')
        summary.append('')
    (ROOT/'docs/serveurs-emule.md').write_text('\n'.join(summary))
    print(snapshot['generated_at'],len(rows),'adresses,',sum(r['etat']==STATES['responding'] for r in rows),'réponses UDP,',len(seeds),'amorces')
if __name__ == '__main__':
    main()
