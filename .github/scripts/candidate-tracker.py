#!/usr/bin/env python3
"""Tracker minimal des essais de la candidate (candidate-emulateur.sh) : rend toujours les partageurs locaux."""
import http.server
import socket
import struct
import sys

PAIRS = b"".join(socket.inet_aton("10.0.2.2") + struct.pack(">H", int(p)) for p in sys.argv[1:])


class Reponse(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        corps = b"d8:intervali30e12:min intervali10e5:peers%d:%se" % (len(PAIRS), PAIRS)
        self.send_response(200)
        self.send_header("Content-Length", str(len(corps)))
        self.end_headers()
        self.wfile.write(corps)


http.server.ThreadingHTTPServer(("0.0.0.0", 6969), Reponse).serve_forever()
