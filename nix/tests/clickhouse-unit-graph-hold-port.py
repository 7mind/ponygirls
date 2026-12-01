#!/usr/bin/env python3
"""For the unit-graph VM checks: another process on the managed ClickHouse server's port. It takes the port as soon as
it is free (at once when the server is down; the moment the server dies otherwise), answers nothing, and holds it until
it is stopped: a start attempt of the server then fails with "address already in use"."""
import socket
import time

while True:
    holder = socket.socket()
    holder.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    try:
        holder.bind(('127.0.0.1', 18123))
        break
    except OSError:
        holder.close()
        time.sleep(0.05)
holder.listen()
time.sleep(86400)
