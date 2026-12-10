"""Loopback-only HTTP/2 priority fixture. Requires h2 and cryptography, never shipped.

Mirrors a nonincremental server scheduler: a large response holds a small response
of the same urgency; incremental requests may interleave. Android connects through
an emulator-only `adb reverse` mapping and trusts the public test CA temporarily.
"""
import argparse
import asyncio
import json
import ssl
from pathlib import Path

import h2.config
import h2.connection
import h2.events
import h2.exceptions
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.serialization.pkcs12 import load_key_and_certificates


async def serve(port, output):
    fixture = Path(__file__).resolve().parents[1] / 'app/src/androidTest/assets/network/server.p12'
    key, cert, _ = load_key_and_certificates(fixture.read_bytes(), b'fixture')
    output.mkdir(parents=True, exist_ok=True)
    (output / 'fixture-key.pem').write_bytes(key.private_bytes(serialization.Encoding.PEM,
        serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
    (output / 'fixture-cert.pem').write_bytes(cert.public_bytes(serialization.Encoding.PEM))
    tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    tls.load_cert_chain(output / 'fixture-cert.pem', output / 'fixture-key.pem')
    tls.set_alpn_protocols(['h2'])

    async def client(reader, writer):
        conn = h2.connection.H2Connection(config=h2.config.H2Configuration(client_side=False, header_encoding='utf-8'))
        conn.initiate_connection()
        conn.update_settings({0x9: 1})  # RFC 9218 extensible priorities.
        writer.write(conn.data_to_send())
        streams = {}
        waiting = []
        requests = []
        next_bulk = 0.0

        def respond(stream, mime, body):
            conn.send_headers(stream, [(':status', '200'), ('content-type', mime),
                ('content-length', str(len(body))), ('cache-control', 'no-store')])
            conn.send_data(stream, body, end_stream=True)

        def release_waiting():
            for stream in waiting:
                small(stream)
            waiting.clear()

        def small(stream):
            body = json.dumps({'largeActive': bool(streams), 'requests': requests}).encode()
            respond(stream, 'application/json', body)

        try:
            while not reader.at_eof():
                try:
                    data = await asyncio.wait_for(reader.read(65536), timeout=0.025)
                except TimeoutError:
                    data = None
                if data == b'':
                    break
                if data:
                    for event in conn.receive_data(data):
                        if isinstance(event, h2.events.RequestReceived):
                            headers = dict(event.headers)
                            path = headers.get(':path', '/')
                            priority = headers.get('priority', '')
                            requests.append({'path': path, 'priority': priority, 'method': headers.get(':method')})
                            print(json.dumps(dict(path=path, priority=priority)), flush=True)
                            if path == '/':
                                body = b"""<!doctype html><title>Waiting</title><link rel='stylesheet' href='/style.css'>
                                <script src='/script.js'></script><p>Waiting for a small response.</p>
                                <script>fetch('/explicit',{headers:{Priority:'u=1'}});
                                fetch('/posted',{method:'POST',body:'fixture'});
                                fetch('/large').then(r=>r.arrayBuffer());
                                setTimeout(()=>fetch('/ready').then(r=>r.text()).then(v=>{
                                document.body.textContent='Ready';document.title='Small response ready|'+v}),40)</script>"""
                                respond(event.stream_id, 'text/html', body)
                            elif path == '/warm':
                                respond(event.stream_id, 'text/html', b'<!doctype html><title>Warm</title><p>Ready.</p>')
                            elif path == '/style.css':
                                respond(event.stream_id, 'text/css', b'body{color:black}')
                            elif path == '/script.js':
                                respond(event.stream_id, 'application/javascript', b'window.fixtureScript=true')
                            elif path == '/large':
                                size = 1024 * 1024
                                conn.send_headers(event.stream_id, [(':status', '200'),
                                    ('content-type', 'application/octet-stream'), ('content-length', str(size)), ('cache-control', 'no-store')])
                                streams[event.stream_id] = size
                            elif path == '/ready':
                                if streams and 'i' not in {v.strip() for v in priority.split(',')}:
                                    waiting.append(event.stream_id)
                                else:
                                    small(event.stream_id)
                            else:
                                respond(event.stream_id, 'text/plain', b'')
                        elif isinstance(event, h2.events.StreamReset):
                            streams.pop(event.stream_id, None)
                            if event.stream_id in waiting:
                                waiting.remove(event.stream_id)
                # Deliberately keep the large stream active for a few seconds.
                now = asyncio.get_running_loop().time()
                bulk = list(streams.items()) if now >= next_bulk else []
                if bulk:
                    next_bulk = now + 0.025
                for stream, remaining in bulk:
                    count = min(8192, remaining, conn.local_flow_control_window(stream))
                    if count <= 0:
                        continue
                    remaining -= count
                    conn.send_data(stream, b'x' * count, end_stream=remaining == 0)
                    if remaining:
                        streams[stream] = remaining
                    else:
                        streams.pop(stream, None)
                if not streams:
                    release_waiting()
                writer.write(conn.data_to_send())
                await writer.drain()
        except (ConnectionError, OSError, h2.exceptions.H2Error):
            pass
        finally:
            writer.close()

    server = await asyncio.start_server(client, '127.0.0.1', port, ssl=tls)
    print(json.dumps({'port': server.sockets[0].getsockname()[1]}), flush=True)
    async with server:
        await server.serve_forever()


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--port', type=int, default=0)
    parser.add_argument('--output', type=Path, default=Path('build/network-h2'))
    args = parser.parse_args()
    asyncio.run(serve(args.port, args.output))
