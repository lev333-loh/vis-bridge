#!/usr/bin/env python3
"""Minimal local WebSocket test server for VisBridge OWL widget (24 bands)."""
import base64
import hashlib
import json
import math
import socket
import threading
import time

PORT = 18765
GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"


def handle_client(conn):
    try:
        req = conn.recv(4096).decode("ascii", errors="ignore")
        keys = [
            l.split(":", 1)[1].strip()
            for l in req.splitlines()
            if l.lower().startswith("sec-websocket-key:")
        ]
        if not keys:
            conn.close()
            return
        accept = base64.b64encode(
            hashlib.sha1((keys[0] + GUID).encode("ascii")).digest()
        ).decode("ascii")
        conn.sendall(
            (
                "HTTP/1.1 101 Switching Protocols\r\n"
                "Upgrade: websocket\r\n"
                "Connection: Upgrade\r\n"
                f"Sec-WebSocket-Accept: {accept}\r\n\r\n"
            ).encode("ascii")
        )
        t0 = time.time()
        while True:
            dt = time.time() - t0
            bands = [
                round(
                    max(
                        0.02,
                        min(
                            1.0,
                            0.45 + 0.45 * math.sin(dt * 3.5 + i * 0.42) * math.cos(dt * 1.3 + i * 0.17),
                        ),
                    ),
                    2,
                )
                for i in range(24)
            ]
            payload = json.dumps(bands, separators=(",", ":")).encode("utf-8")
            frame = bytes([0x81, len(payload)]) + payload
            conn.sendall(frame)
            time.sleep(1 / 30)
    except OSError:
        pass
    finally:
        conn.close()


def main():
    srv = socket.socket()
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("127.0.0.1", PORT))
    srv.listen(8)
    print(f"Listening on ws://127.0.0.1:{PORT}")
    while True:
        conn, _ = srv.accept()
        threading.Thread(target=handle_client, args=(conn,), daemon=True).start()


if __name__ == "__main__":
    main()
