# The fastest a separate Python service gets over loopback: length-prefixed bytes on one TCP connection, no HTTP.
import socket
import struct


def read_exactly(conn, n):
    data = bytearray()
    while len(data) < n:
        chunk = conn.recv(n - len(data))
        if not chunk:
            raise EOFError
        data += chunk
    return bytes(data)


server = socket.socket()
server.bind(("127.0.0.1", 0))
server.listen(1)
print(server.getsockname()[1], flush=True)
conn, _ = server.accept()
conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
try:
    while True:
        (length,) = struct.unpack(">I", read_exactly(conn, 4))
        body = read_exactly(conn, length)
        conn.sendall(struct.pack(">I", len(body)) + body)
except EOFError:
    pass
