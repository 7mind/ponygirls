#!/usr/bin/env python3
"""The safety interlock of with-owned-clickhouse.py's native server: it signals its server's process group only while
the server is its unreaped child. Once the child was reaped its pid, and with it the group's id, can belong to anyone,
so nothing may be signalled by that number again (a kill by a suite, then the cleanup at the end, is that case).
And what keeps the server one and the same while the wrapper ends: the gate of the control verbs. Once the end has
begun no verb begins, so no server is started that the end's scans were not told of, or behind the removal.
Usage: with-owned-clickhouse-test.py PATH/with-owned-clickhouse.py; needs no ClickHouse: the server is a stand-in.
"""
import importlib.util
from pathlib import Path
import signal
import socket
import sys
import tempfile
import threading

spec=importlib.util.spec_from_file_location('owned',sys.argv[1])
owned=importlib.util.module_from_spec(spec)
spec.loader.exec_module(owned)

signalled=[]
killpg=owned.os.killpg
def recording(group,signum):
    signalled.append((group,signum))
    killpg(group,signum)
owned.os.killpg=recording

with tempfile.TemporaryDirectory(prefix='ponygirls-owned-ch-interlock-') as name:
    root=Path(name)
    stand_in=root/'clickhouse'
    stand_in.write_text(f'#!{sys.executable}\nimport time\ntime.sleep(600)\n')
    stand_in.chmod(0o700)

    # A kill reaches the group of the unreaped child, once, and reaps it.
    server=owned.NativeServer(root,str(stand_in))
    server.start()
    pid=server.process.pid
    assert server.running() and server.processes()=={pid}
    server.kill()
    assert signalled==[(pid,signal.SIGKILL)],signalled
    assert server.process.returncode==-signal.SIGKILL and not server.running()

    # After the reaping nothing names the pid again: not the cleanup, not a second kill, not the workload's bookkeeping.
    server.remove()
    server.kill()
    assert signalled==[(pid,signal.SIGKILL)],f'signalled a group that is no longer the server\'s: {signalled}'
    assert server.processes()==set(),'a reaped pid is still treated as the server'

    # A server that ended by itself is the wrapper's until it is reaped: the cleanup may signal its group, and reaps it.
    server.start()
    second=server.process.pid
    killpg(second,signal.SIGKILL)
    owned.os.waitid(owned.os.P_PID,second,owned.os.WEXITED|owned.os.WNOWAIT)
    assert server.processes()=={second}
    server.remove()
    assert signalled==[(pid,signal.SIGKILL),(second,signal.SIGKILL)],signalled
    assert server.process.returncode==-signal.SIGKILL and server.processes()==set()
    server.remove()
    assert len(signalled)==2,signalled

    # A server that was never started has nothing to signal.
    fresh_root=root/'fresh'
    fresh_root.mkdir()
    fresh=owned.NativeServer(fresh_root,str(stand_in))
    fresh.remove()
    assert len(signalled)==2 and fresh.processes()==set()

    # The gate of the control verbs, through the thread that serves the control socket. Before the mark, a verb that
    # takes the gate's lock reaches the server: here a kill of the running stand-in, answered `ok`.
    gated_root=root/'gated'
    gated_root.mkdir()
    gated=owned.NativeServer(gated_root,str(stand_in))
    gate=owned.ControlGate(gated)
    address=str(gated_root/'control.socket')
    listener=socket.socket(socket.AF_UNIX)
    listener.bind(address)
    listener.listen()
    threading.Thread(target=owned.serve_control,args=(listener,gate),daemon=True).start()
    def connected():
        client=socket.socket(socket.AF_UNIX)
        client.settimeout(10)  # a verb that is carried out where it must be refused would wait for the stand-in to answer
        client.connect(address)
        return client
    def sent(client,verb):
        client.sendall((verb+'\n').encode())
        return client
    def answered(client):
        with client: return client.makefile().readline().strip()
    gated.start()
    third=gated.process.pid
    assert answered(sent(connected(),'kill'))=='ok'
    assert signalled==[(pid,signal.SIGKILL),(second,signal.SIGKILL),(third,signal.SIGKILL)] and gated.processes()==set()

    # Two verbs that are on their way when the end begins: the first on a connection that the thread has accepted and
    # whose verb it waits for, the second sent whole and queued behind the first.
    accepted=connected()
    queued=sent(connected(),'start')
    # The end is entered under the lock: asked for while a verb holds the lock (this test, in its place), it waits.
    gate.lock.acquire()
    ending=threading.Thread(target=gate.end)
    ending.start()
    ending.join(0.3)
    assert ending.is_alive() and not gate.ending,'the end did not wait for the verb that holds the lock'
    gate.lock.release()
    ending.join()
    assert gate.ending

    # From here no verb begins: those two and one sent now are each answered with the refusal. No server is started
    # (the fixture's process is the killed one still) and nothing is signalled.
    refusal='failed: the fixture is ending'
    sent(accepted,'start')
    assert [answered(accepted),answered(queued),answered(sent(connected(),'kill'))]==[refusal]*3
    assert gated.process.pid==third and gated.process.returncode==-signal.SIGKILL and gated.processes()==set() and len(signalled)==3
    listener.close()
print('with-owned-clickhouse interlock: the server\'s group is signalled only while its leader is unreaped; no control verb begins once the wrapper has begun to end')
