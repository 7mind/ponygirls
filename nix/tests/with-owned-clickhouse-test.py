#!/usr/bin/env python3
"""The safety interlock of with-owned-clickhouse.py's native server: it signals its server's process group only while
the server is its unreaped child. Once the child was reaped its pid, and with it the group's id, can belong to anyone,
so nothing may be signalled by that number again (a kill by a suite, then the cleanup at the end, is that case).
Usage: with-owned-clickhouse-test.py PATH/with-owned-clickhouse.py; needs no ClickHouse: the server is a stand-in.
"""
import importlib.util
from pathlib import Path
import signal
import sys
import tempfile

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
print('with-owned-clickhouse interlock: the server\'s group is signalled only while its leader is unreaped')
