#!/usr/bin/env python3
"""Run a bounded test command against ONLY a new disposable MongoDB server.
No connection argument accepted: fixtures can never select a live server.
Usage: with-owned-mongodb.py [--child-timeout-seconds=N] [--data-root=DIR] [--three-members] COMMAND [ARG...]
The command is stopped after N seconds (default CHILD_TIMEOUT_SECONDS, at most MAX_CHILD_TIMEOUT_SECONDS) with exit
EXIT_TIMEOUT. --data-root puts the private directory under DIR (an absolute directory of this user) instead of TMPDIR.

The server is a process of the binary named by MONGODB_BIN (`mongod` of the flake's nixpkgs: Nix checks and the pinned
shell): a replica set of its own (one member by default, three with --three-members). Each member uses a loopback port
chosen here, no Unix socket, no authentication, data and log in a private temporary directory, ended and removed with
the command. The replica set is initiated here over the server's wire protocol (the standard library alone), and the
command starts once the set has a primary and the other members are secondaries.

The command gets:
  MONGODB_TEST_URL              mongodb://<loopback members>/?replicaSet=<name>
  PONYGIRLS_OWNED_MONGODB_ROOT  the private directory; its file .owned-test-only names the marker and the URL
"""
import contextlib
import ctypes
import os
from pathlib import Path
import secrets
import signal
import socket
import struct
import subprocess
import sys
import tempfile
import time

CHILD_TIMEOUT_SECONDS=3600
MAX_CHILD_TIMEOUT_SECONDS=86400
CHILD_TIMEOUT_OPTION='--child-timeout-seconds'
DATA_ROOT_OPTION='--data-root'
THREE_MEMBERS_OPTION='--three-members'
EXIT_USAGE=2
CHILD_STOP_SECONDS=15
SERVER_START_SECONDS=120
SERVER_STOP_SECONDS=30
POLL_SECONDS=0.1
EXIT_TIMEOUT=124
TERMINATION_SIGNALS=(signal.SIGTERM,signal.SIGINT)
PR_SET_CHILD_SUBREAPER=36
MARKER='ponygirls-owned-mongodb-test-v1'
# The storage engine's cache of an owned server, in GiB: the least that lets one transaction change some hundred MiB
# (a transaction may dirty about a fifth of the cache), and small enough for a server a test group.
CACHE_GIB='1'
# The oplog of an owned server, in MiB: the server's least. Its default is a twentieth of the free disk.
OPLOG_MIB='990'
# The period of an owned server's logical session cache, in milliseconds: the fixture's longest run (a day). At its
# default of five minutes the server itself sends `update` and `delete` to `config.system.sessions` for the sessions its
# clients opened and ended, and those count in `serverStatus.metrics.commands`, by which suites tell that a refused
# operation wrote nothing: a refresh inside such a window failed a case that wrote nothing (measured on 15 December
# 2026: one session opened, no client write, `update` moved by one at 300 s). A parameter of the server's start only.
SESSION_REFRESH_MILLIS='86400000'
OP_MSG=2013
SERVER_LOG='mongod.log'
SERVER_OUTPUT='mongod.out'
LOG_END_LINES=20


class Terminated(Exception):
    def __init__(self,signum):
        super().__init__(signal.Signals(signum).name)
        self.signum=signum


class Termination:
    """TERM/INT interrupt only the blocking waits inside interruptible(). Elsewhere, cleanup included, a signal is
    recorded and raised at the next check, so cleanup is never cut short; repeats are ignored."""
    def __init__(self):
        self.signum=None
        self.armed=False
        for termination in TERMINATION_SIGNALS: signal.signal(termination,self.handle)

    def handle(self,signum,frame):
        if self.signum is None: self.signum=signum
        if self.armed:
            self.armed=False
            raise Terminated(self.signum)

    def check(self):
        if self.signum is not None: raise Terminated(self.signum)

    @contextlib.contextmanager
    def interruptible(self):
        self.check()
        self.armed=True
        try: yield
        finally: self.armed=False
        self.check()


def process_state(pid):
    """(state, parent pid) from /proc/PID/stat, or None once the process is gone."""
    try: stat=Path(f'/proc/{pid}/stat').read_text()
    except (FileNotFoundError,ProcessLookupError): return None
    fields=stat[stat.rindex(')')+2:].split()
    return fields[0],int(fields[1])


def live_descendants(excluded):
    """Live (non-zombie) processes below this one, from /proc, without the server PIDs in `excluded` and their descendants."""
    parents={}
    for entry in Path('/proc').iterdir():
        if not entry.name.isdigit(): continue
        state=process_state(entry.name)
        if state is not None and state[0]!='Z': parents[int(entry.name)]=state[1]
    found,frontier=set(),{os.getpid()}
    while frontier:
        frontier={pid for pid,parent in parents.items() if parent in frontier and pid not in excluded}-found
        found|=frontier
    return found


def signal_descendant(pid,tree,signum):
    """The pidfd pins the process; it is signalled only if its parent is still in the tree, so a reused pid is never hit."""
    try: descriptor=os.pidfd_open(pid)
    except ProcessLookupError: return
    try:
        state=process_state(pid)
        if state is not None and state[1] in tree|{os.getpid()}: signal.pidfd_send_signal(descriptor,signum)
    except ProcessLookupError: pass
    finally: os.close(descriptor)


def stop_workload(child,servers):
    """Stops every process below the wrapper but the servers: TERM, then KILL after CHILD_STOP_SECONDS. As child
    subreaper the wrapper inherits orphans, so commands that leave the child's process group or session and those
    whose parent already exited are found too. Returns when none is left."""
    server_pids={server.pid for server in servers}
    for signum in (signal.SIGTERM,signal.SIGKILL):
        signalled=set()
        deadline=time.monotonic()+CHILD_STOP_SECONDS
        while time.monotonic()<deadline:
            child.poll()
            remaining=live_descendants(server_pids)
            if not remaining: return
            for pid in remaining-signalled: signal_descendant(pid,remaining,signum)
            signalled|=remaining
            reap_orphans(child,server_pids)
            time.sleep(POLL_SECONDS)
    raise RuntimeError(f'processes survived SIGKILL: {sorted(live_descendants(server_pids))}')


def reap_orphans(child,server_pids):
    """Inherited orphans are children of the wrapper once they exit; the child and servers are left to Popen."""
    for entry in Path('/proc').iterdir():
        if not entry.name.isdigit() or int(entry.name) in server_pids|{child.pid}: continue
        if process_state(entry.name)==('Z',os.getpid()):
            try: os.waitpid(int(entry.name),os.WNOHANG)
            except ChildProcessError: pass


class Usage(Exception):
    pass


def parse_arguments(arguments):
    """(child timeout in seconds, data root or None, member count, command). Each option at most once; a timeout
    outside 1..MAX_CHILD_TIMEOUT_SECONDS, a data root that is not an absolute directory of this user, or no command is
    refused."""
    timeout,data_root,seen=CHILD_TIMEOUT_SECONDS,None,set()
    members=1
    while arguments and (arguments[0]==THREE_MEMBERS_OPTION or arguments[0].startswith((CHILD_TIMEOUT_OPTION+'=',DATA_ROOT_OPTION+'='))):
        option,_,value=arguments[0].partition('=')
        if option in seen: raise Usage(f'{option} given twice')
        seen.add(option)
        if option==CHILD_TIMEOUT_OPTION:
            if not (value.isascii() and value.isdecimal()) or not 1<=int(value)<=MAX_CHILD_TIMEOUT_SECONDS:
                raise Usage(f'{CHILD_TIMEOUT_OPTION}=N needs an integer N in 1..{MAX_CHILD_TIMEOUT_SECONDS}, got {value!r}')
            timeout=int(value)
        elif option==THREE_MEMBERS_OPTION: members=3
        else:
            data_root=Path(value)
            if not data_root.is_absolute() or not data_root.is_dir() or data_root.stat().st_uid!=os.getuid():
                raise Usage(f'{DATA_ROOT_OPTION}=DIR needs an existing absolute directory owned by this user, got {value!r}')
        arguments=arguments[1:]
    if not arguments: raise Usage('a command is required')
    return timeout,data_root,members,arguments


def bson_element(name,value):
    key=name.encode()+b'\0'
    if isinstance(value,bool): return b'\x08'+key+(b'\1' if value else b'\0')
    if isinstance(value,int): return b'\x10'+key+struct.pack('<i',value)
    if isinstance(value,str):
        text=value.encode()+b'\0'
        return b'\x02'+key+struct.pack('<i',len(text))+text
    if isinstance(value,dict): return b'\x03'+key+bson_document(value)
    if isinstance(value,list): return b'\x04'+key+bson_document({str(index): item for index,item in enumerate(value)})
    raise TypeError(f'no BSON form here for {type(value).__name__}')


def bson_document(fields):
    body=b''.join(bson_element(name,value) for name,value in fields.items())+b'\0'
    return struct.pack('<i',len(body)+4)+body


# The bytes of a BSON value after its name, by its type: a fixed width, or a function of the bytes from its start.
BSON_WIDTHS={0x01: 8,0x07: 12,0x08: 1,0x09: 8,0x0a: 0,0x10: 4,0x11: 8,0x12: 8,0x13: 16,0xff: 0,0x7f: 0}


def bson_fields(document):
    """The top-level fields of a BSON document that are a boolean, a number or a text; the others are passed over."""
    fields,at,end={},4,struct.unpack_from('<i',document)[0]-1
    while at<end:
        kind=document[at]
        stop=document.index(b'\0',at+1)
        name,at=document[at+1:stop].decode(),stop+1
        if kind in BSON_WIDTHS:
            width=BSON_WIDTHS[kind]
            if kind==0x01: fields[name]=struct.unpack_from('<d',document,at)[0]
            elif kind==0x08: fields[name]=document[at]!=0
            elif kind==0x10: fields[name]=struct.unpack_from('<i',document,at)[0]
            elif kind==0x12: fields[name]=struct.unpack_from('<q',document,at)[0]
        elif kind==0x02:
            width=4+struct.unpack_from('<i',document,at)[0]
            fields[name]=document[at+4:at+width-1].decode()
        elif kind in (0x03,0x04): width=struct.unpack_from('<i',document,at)[0]
        elif kind==0x05: width=5+struct.unpack_from('<i',document,at)[0]
        else: raise ValueError(f'BSON type {kind:#x} in an answer of the server')
        at+=width
    return fields


def read_exactly(connection,count):
    data=b''
    while len(data)<count:
        part=connection.recv(count-len(data))
        if not part: raise ConnectionError('the server closed the connection')
        data+=part
    return data


def command(port,fields):
    """One command of the `admin` database over a connection of its own: the top-level fields of the server's answer."""
    body=struct.pack('<I',0)+b'\0'+bson_document({**fields,'$db': 'admin'})
    with socket.create_connection(('127.0.0.1',port),timeout=10) as connection:
        connection.sendall(struct.pack('<iiii',16+len(body),1,0,OP_MSG)+body)
        length,_,_,code=struct.unpack('<iiii',read_exactly(connection,16))
        answer=read_exactly(connection,length-16)
    if code!=OP_MSG or answer[4]!=0: raise ValueError('an answer of the server that is no single document')
    return bson_fields(answer[5:])


def start_server(binary,root,port,name,test_commands):
    """Launch one owned member. Its launch is not interruptible, so the caller can always stop it."""
    (root/'data').mkdir()
    # What the process prints before it opens its log (a refused option, an abort at its start) is kept beside the log.
    extra=['--setParameter','enableTestCommands=1'] if test_commands else []
    with open(root/SERVER_OUTPUT,'wb') as output:
        return subprocess.Popen([binary,'--dbpath',str(root/'data'),'--port',str(port),'--bind_ip','127.0.0.1','--nounixsocket',
            '--replSet',name,'--logpath',str(root/SERVER_LOG),'--wiredTigerCacheSizeGB',CACHE_GIB,'--oplogSize',OPLOG_MIB,
            '--setParameter','diagnosticDataCollectionEnabled=false',
            '--setParameter',f'logicalSessionRefreshMillis={SESSION_REFRESH_MILLIS}',*extra],stdout=output,stderr=subprocess.STDOUT,start_new_session=True)


def await_set(servers,roots,ports,name,termination):
    deadline=time.monotonic()+SERVER_START_SECONDS
    initiated=False
    while True:
        with termination.interruptible(): time.sleep(POLL_SECONDS)
        for server,root in zip(servers,roots):
            if server.poll() is not None: raise RuntimeError('the server ended while starting:\n'+log_end(root))
        if time.monotonic()>deadline: raise RuntimeError('the set did not become ready in time:\n'+'\n'.join(map(log_end,roots)))
        try:
            if not initiated:
                if len(ports)>1:
                    # replSetInitiate needs every proposed member to be listening.
                    for port in ports: command(port,{'hello': 1})
                members=[{'_id': i,'host': f'127.0.0.1:{port}'} for i,port in enumerate(ports)]
                answer=command(ports[0],{'replSetInitiate': {'_id': name,'members': members}})
                if answer.get('ok')!=1.0: raise RuntimeError(f'the replica set was not initiated: {answer}')
                initiated=True
            states=[command(port,{'hello': 1}) for port in ports]
            if sum(bool(state.get('isWritablePrimary')) for state in states)==1 and sum(bool(state.get('secondary')) for state in states)==len(ports)-1:
                return
        except (ConnectionError,OSError): pass


def log_end(root):
    """The last lines of what the server printed and of its log."""
    def end(name):
        try: return '\n'.join((root/name).read_text(errors='replace').splitlines()[-LOG_END_LINES:]) or '(empty)'
        except OSError: return '(none)'
    return f'printed:\n{end(SERVER_OUTPUT)}\nlog:\n{end(SERVER_LOG)}'


def stop_server(server):
    if server.poll() is None:
        server.terminate()
        try: server.wait(SERVER_STOP_SECONDS)
        except subprocess.TimeoutExpired:
            server.kill()
            server.wait()


def main(termination,child_timeout,data_root,members,command_line):
    os.umask(0o077)
    binary=os.environ.get('MONGODB_BIN')
    if not binary: raise Usage('MONGODB_BIN names no mongod: use the pinned shell (nix develop .#backend or .#chronicle)')
    with tempfile.TemporaryDirectory(prefix='ponygirls-owned-mongodb-',dir=data_root) as directory:
        root=Path(directory)
        with contextlib.ExitStack() as reservations:
            ports=[]
            for _ in range(members):
                sock=reservations.enter_context(socket.socket())
                sock.bind(('127.0.0.1',0)); ports.append(sock.getsockname()[1])
        name='owned'+secrets.token_hex(4)
        seeds=','.join(f'127.0.0.1:{port}' for port in ports)
        url=f'mongodb://{seeds}/?replicaSet={name}'
        (root/'.owned-test-only').write_text(f'{MARKER} {url}\n')
        with contextlib.ExitStack() as cleanup:
            servers,roots=[],[]
            for index,port in enumerate(ports):
                member_root=root if members==1 else root/f'member-{index}'
                if members!=1: member_root.mkdir()
                server=start_server(binary,member_root,port,name,test_commands=members==3)
                cleanup.callback(stop_server,server)
                servers.append(server)
                roots.append(member_root)
            await_set(servers,roots,ports,name,termination)
            env=dict(os.environ,MONGODB_TEST_URL=url,PONYGIRLS_OWNED_MONGODB_ROOT=str(root))
            if ctypes.CDLL(None,use_errno=True).prctl(PR_SET_CHILD_SUBREAPER,1,0,0,0)!=0:
                raise OSError(ctypes.get_errno(),'prctl(PR_SET_CHILD_SUBREAPER)')
            child=subprocess.Popen(command_line,env=env,start_new_session=True)
            try:
                with termination.interruptible():
                    try: return child.wait(timeout=child_timeout)
                    except subprocess.TimeoutExpired: return EXIT_TIMEOUT
            finally:
                # Also after a normal exit: nothing of the workload may outlive the servers.
                stop_workload(child,servers)

if __name__=='__main__':
    try: child_timeout,data_root,members,command_line=parse_arguments(sys.argv[1:])
    except Usage as usage:
        print(f'with-owned-mongodb: {usage}',file=sys.stderr)
        sys.exit(EXIT_USAGE)
    termination=Termination()
    try:
        status=main(termination,child_timeout,data_root,members,command_line)
        termination.check()
    except Usage as usage:
        print(f'with-owned-mongodb: {usage}',file=sys.stderr)
        status=EXIT_USAGE
    except Terminated as terminated:
        status=128+terminated.signum
    sys.exit(status)
