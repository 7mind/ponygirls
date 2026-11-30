#!/usr/bin/env python3
"""Run a bounded test command against ONLY a new disposable ClickHouse server.
No connection argument accepted: fixtures can never select a live server.
Usage: with-owned-clickhouse.py [--child-timeout-seconds=N] [--docker] COMMAND [ARG...]; the command is stopped after N
seconds (default CHILD_TIMEOUT_SECONDS, at most MAX_CHILD_TIMEOUT_SECONDS) with exit EXIT_TIMEOUT.

Without --docker the server is a process of the binary named by CLICKHOUSE_BIN (the flake's nixpkgs build: Nix checks and
the pinned shell): embedded configuration, loopback ports chosen here, data and logs in a private temporary directory,
killed and removed at the end. With --docker it is a container of the official image of the same version, named
ponygirls-ch-test-<token>, published on 127.0.0.1 only, with memory and CPU limits and no host mount, removed with its
volume at the end; only a container that carries this run's label is ever stopped or removed.

The command gets, either way:
  CLICKHOUSE_TEST_URL            http://127.0.0.1:<port>, the server's HTTP interface
  CLICKHOUSE_TEST_USER           the user to name
  CLICKHOUSE_TEST_PASSWORD_FILE  a file that holds that user's password (--docker only: the image requires one)
  CLICKHOUSE_TEST_CONTROL        an executable: `kill` ends the server with SIGKILL, `start` starts it again on the same
                                 data and the same port and returns once it answers; each exits 0 or prints the reason
  PONYGIRLS_OWNED_CLICKHOUSE_ROOT  the private directory; its file .owned-test-only names the marker and the URL
"""
import contextlib
import ctypes
import os
from pathlib import Path
import secrets
import signal
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request

CHILD_TIMEOUT_SECONDS=3600
MAX_CHILD_TIMEOUT_SECONDS=86400
CHILD_TIMEOUT_OPTION='--child-timeout-seconds'
DOCKER_OPTION='--docker'
EXIT_USAGE=2
CHILD_STOP_SECONDS=15
POLL_SECONDS=0.1
EXIT_TIMEOUT=124
TERMINATION_SIGNALS=(signal.SIGTERM,signal.SIGINT)
PR_SET_CHILD_SUBREAPER=36
MARKER='ponygirls-owned-clickhouse-test-v1'
READY_SECONDS=120
PROBE_SECONDS=2
CONTROL_SECONDS=READY_SECONDS+30
CONTROL_VERBS=('kill','start')
# The version of the flake's nixpkgs build (clickhouse 26.10.4.207), pinned by digest.
DOCKER_IMAGE='clickhouse/clickhouse-server:26.10.4.207@sha256:4f491abc44d9f4a1747c033c35ddd5bc385521305d85ca8251ba0824ff597035'
DOCKER_NAME_PREFIX='ponygirls-ch-test-'
DOCKER_LABEL='ponygirls.owned-clickhouse-test'
DOCKER_MEMORY='6g'
DOCKER_CPUS='4'
DOCKER_SECONDS=300
DOCKER_HTTP_PORT=8123
USER='default'
# The embedded configuration listens on these besides HTTP; each gets a loopback port of its own.
NATIVE_OTHER_PORTS=('tcp_port','interserver_http_port','mysql_port','postgresql_port')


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
    """Live (non-zombie) processes below this one, from /proc, without the trees below `excluded` (the server's)."""
    parents={}
    for entry in Path('/proc').iterdir():
        if not entry.name.isdigit(): continue
        state=process_state(entry.name)
        if state is not None and state[0]!='Z': parents[int(entry.name)]=state[1]
    found,frontier=set(),{os.getpid()}
    while frontier:
        frontier={pid for pid,parent in parents.items() if parent in frontier}-found-excluded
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


def stop_workload(child,server):
    """Stops every process below the wrapper except the server: TERM, then KILL after CHILD_STOP_SECONDS. As child
    subreaper the wrapper inherits orphans, so commands that leave the child's process group or session and those whose
    parent already exited are found too. Returns when none is left."""
    for signum in (signal.SIGTERM,signal.SIGKILL):
        signalled=set()
        deadline=time.monotonic()+CHILD_STOP_SECONDS
        while time.monotonic()<deadline:
            child.poll()
            remaining=live_descendants(server.processes())
            if not remaining: return
            for pid in remaining-signalled: signal_descendant(pid,remaining,signum)
            signalled|=remaining
            reap_orphans(child,server.processes())
            time.sleep(POLL_SECONDS)
    raise RuntimeError(f'processes survived SIGKILL: {sorted(live_descendants(server.processes()))}')


def reap_orphans(child,excluded):
    """Inherited orphans are children of the wrapper once they exit; the child and the server are left to Popen."""
    for entry in Path('/proc').iterdir():
        if not entry.name.isdigit() or int(entry.name)==child.pid or int(entry.name) in excluded: continue
        if process_state(entry.name)==('Z',os.getpid()):
            try: os.waitpid(int(entry.name),os.WNOHANG)
            except ChildProcessError: pass


class Usage(Exception):
    pass


def parse_arguments(arguments):
    """(child timeout in seconds, docker, command). Each option at most once, before the command; a timeout outside
    1..MAX_CHILD_TIMEOUT_SECONDS or no command is refused."""
    timeout,docker,seen=CHILD_TIMEOUT_SECONDS,False,set()
    while arguments and (arguments[0]==DOCKER_OPTION or arguments[0].startswith(CHILD_TIMEOUT_OPTION+'=')):
        option,_,value=arguments[0].partition('=')
        if option in seen: raise Usage(f'{option} given twice')
        seen.add(option)
        if option==DOCKER_OPTION: docker=True
        else:
            if not (value.isascii() and value.isdecimal()) or not 1<=int(value)<=MAX_CHILD_TIMEOUT_SECONDS:
                raise Usage(f'{CHILD_TIMEOUT_OPTION}=N needs an integer N in 1..{MAX_CHILD_TIMEOUT_SECONDS}, got {value!r}')
            timeout=int(value)
        arguments=arguments[1:]
    if not arguments: raise Usage('a command is required')
    return timeout,docker,arguments


def free_port():
    with socket.socket() as sock:
        sock.bind(('127.0.0.1',0))
        return sock.getsockname()[1]


class Server:
    """What both servers share: the loopback HTTP port, the readiness probe and the two control verbs."""
    def __init__(self,root):
        self.root=root
        self.port=free_port()
        self.url=f'http://127.0.0.1:{self.port}'

    def headers(self): return {'X-ClickHouse-User':USER}

    def answers(self):
        request=urllib.request.Request(self.url+'/?query=SELECT%201',headers=self.headers())
        try:
            with urllib.request.urlopen(request,timeout=PROBE_SECONDS) as answer: return answer.read().strip()==b'1'
        except (urllib.error.URLError,OSError): return False

    def wait_ready(self):
        deadline=time.monotonic()+READY_SECONDS
        while time.monotonic()<deadline:
            if not self.running(): raise RuntimeError(f'the server ended while starting\n{self.diagnostics()}')
            if self.answers(): return
            time.sleep(POLL_SECONDS)
        raise RuntimeError(f'the server did not answer within {READY_SECONDS}s\n{self.diagnostics()}')

    def control(self,verb):
        if verb=='kill':
            if not self.running(): raise RuntimeError('the server is not running')
            self.kill()
        elif verb=='start':
            if self.running(): raise RuntimeError('the server is running')
            self.start()
            self.wait_ready()
        else: raise RuntimeError(f'unknown verb {verb!r}')


class NativeServer(Server):
    """A process of the binary this wrapper started, in a session of its own; nothing else is ever signalled.
    The server's pid, and with it the id of its process group, is this wrapper's exactly while the child is unreaped:
    an unreaped child keeps its pid whatever its state. Once it was reaped the number can belong to any process, so
    the group is signalled, and the pid named at all, only before that."""
    def __init__(self,root,binary):
        super().__init__(root)
        self.binary=binary
        self.data=root/'data'
        self.data.mkdir()
        self.others=[free_port() for _ in NATIVE_OTHER_PORTS]
        self.process=None

    def environment(self): return {'CLICKHOUSE_TEST_USER':USER}

    def start(self):
        arguments=[self.binary,'server','--',f'--path={self.data}/',f'--http_port={self.port}','--listen_host=127.0.0.1',
            '--logger.level=warning',f'--logger.log={self.root}/server.log',f'--logger.errorlog={self.root}/server.err.log','--logger.console=0']
        arguments+=[f'--{name}={port}' for name,port in zip(NATIVE_OTHER_PORTS,self.others)]
        self.process=subprocess.Popen(arguments,cwd=self.data,stdin=subprocess.DEVNULL,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,start_new_session=True)

    def unreaped(self):
        """Popen sets returncode when it reaps the child, and nothing else here reaps it (reap_orphans leaves it out)."""
        return self.process is not None and self.process.returncode is None

    def running(self): return self.process is not None and self.process.poll() is None

    def processes(self): return {self.process.pid} if self.unreaped() else set()

    def kill(self):
        # The session is the server's own: SIGKILL reaches the server and whatever it forked, and nothing else.
        if self.unreaped():
            with contextlib.suppress(ProcessLookupError): os.killpg(self.process.pid,signal.SIGKILL)
            self.process.wait()

    def remove(self): self.kill()

    def diagnostics(self):
        log=self.root/'server.err.log'
        return log.read_text(errors='replace')[-4000:] if log.exists() else '(no server log)'


class DockerServer(Server):
    """A container this wrapper created. Every later docker command names it and first checks its label against this
    run's token, so a container of the same name that this run did not create is refused, never stopped or removed."""
    def __init__(self,root):
        super().__init__(root)
        self.token=secrets.token_hex(8)
        self.name=DOCKER_NAME_PREFIX+self.token
        self.password=root/'password'
        self.password.write_text(secrets.token_urlsafe(24)+'\n')
        self.created=False

    def headers(self): return {'X-ClickHouse-User':USER,'X-ClickHouse-Key':self.password.read_text().strip()}

    def environment(self): return {'CLICKHOUSE_TEST_USER':USER,'CLICKHOUSE_TEST_PASSWORD_FILE':str(self.password)}

    def docker(self,*arguments,check=True):
        done=subprocess.run(('docker',)+arguments,stdin=subprocess.DEVNULL,capture_output=True,text=True,timeout=DOCKER_SECONDS)
        if check and done.returncode!=0: raise RuntimeError(f'docker {arguments[0]} failed ({done.returncode}): {done.stderr.strip()[-2000:]}')
        return done

    def owned(self):
        label=self.docker('inspect','--format','{{ index .Config.Labels "'+DOCKER_LABEL+'" }}',self.name,check=False)
        return label.returncode==0 and label.stdout.strip()==self.token

    def start(self):
        if not self.created:
            # The password reaches the container through a private file, not through a command line.
            environment=self.root/'container.env'
            environment.write_text(f'CLICKHOUSE_PASSWORD={self.password.read_text().strip()}\n')
            self.docker('create','--name',self.name,'--label',f'{DOCKER_LABEL}={self.token}','--memory',DOCKER_MEMORY,'--cpus',DOCKER_CPUS,
                '--ulimit','nofile=262144:262144','-p',f'127.0.0.1:{self.port}:{DOCKER_HTTP_PORT}','--env-file',str(environment),DOCKER_IMAGE)
            self.created=True
        if not self.owned(): raise RuntimeError(f'refused: container {self.name} does not carry this run\'s label')
        self.docker('start',self.name)

    def running(self):
        if not self.created or not self.owned(): return False
        state=self.docker('inspect','--format','{{ .State.Running }}',self.name,check=False)
        return state.returncode==0 and state.stdout.strip()=='true'

    def processes(self): return set()

    def kill(self):
        if not self.owned(): raise RuntimeError(f'refused: container {self.name} does not carry this run\'s label')
        self.docker('kill','--signal','KILL',self.name)
        self.docker('wait',self.name)

    def remove(self):
        if self.created and self.owned(): self.docker('rm','-f','-v',self.name)

    def diagnostics(self):
        return self.docker('logs','--tail','40',self.name,check=False).stderr[-4000:] if self.created and self.owned() else '(no container)'


CONTROL_CLIENT='''#!{python}
import socket,sys
if len(sys.argv)!=2 or sys.argv[1] not in {verbs!r}: sys.exit('usage: control {usage}')
with socket.socket(socket.AF_UNIX) as fixture:
    fixture.settimeout({seconds})
    fixture.connect({address!r})
    fixture.sendall((sys.argv[1]+'\\n').encode())
    answer=fixture.makefile().readline().strip()
if answer!='ok': sys.exit(answer or 'no answer from the fixture')
'''


def serve_control(listener,server,lock):
    """One verb per connection, answered `ok` or with the reason. Ends when the listener is closed."""
    while True:
        try: connection,_=listener.accept()
        except OSError: return
        with connection:
            try:
                verb=connection.makefile().readline().strip()
                with lock: server.control(verb)
                answer='ok'
            except Exception as failure:  # the reason goes to the caller of the control command
                answer='failed: '+' '.join(str(failure).split())
            with contextlib.suppress(OSError): connection.sendall((answer+'\n').encode())


def main(termination,child_timeout,docker,command):
    os.umask(0o077)
    binary=os.environ.get('CLICKHOUSE_BIN')
    if not docker and not binary: raise Usage('CLICKHOUSE_BIN must name the clickhouse binary (nix develop .#backend), or pass --docker')
    with tempfile.TemporaryDirectory(prefix='ponygirls-owned-ch-') as name:
        root=Path(name)
        server=DockerServer(root) if docker else NativeServer(root,binary)
        (root/'.owned-test-only').write_text(f'{MARKER} {server.url}\n')
        lock=threading.Lock()
        address=str(root/'control.socket')
        listener=socket.socket(socket.AF_UNIX)
        listener.bind(address)
        listener.listen()
        control=root/'control'
        control.write_text(CONTROL_CLIENT.format(python=sys.executable,verbs=CONTROL_VERBS,usage='|'.join(CONTROL_VERBS),seconds=CONTROL_SECONDS,address=address))
        control.chmod(0o700)
        if ctypes.CDLL(None,use_errno=True).prctl(PR_SET_CHILD_SUBREAPER,1,0,0,0)!=0:
            raise OSError(ctypes.get_errno(),'prctl(PR_SET_CHILD_SUBREAPER)')
        try:
            with termination.interruptible():
                server.start()
                server.wait_ready()
            threading.Thread(target=serve_control,args=(listener,server,lock),daemon=True).start()
            env=dict(os.environ,CLICKHOUSE_TEST_URL=server.url,CLICKHOUSE_TEST_CONTROL=str(control),PONYGIRLS_OWNED_CLICKHOUSE_ROOT=str(root))
            env.pop('CLICKHOUSE_TEST_PASSWORD_FILE',None)
            env.update(server.environment())
            child=subprocess.Popen(command,env=env,start_new_session=True)
            try:
                with termination.interruptible():
                    try: return child.wait(timeout=child_timeout)
                    except subprocess.TimeoutExpired: return EXIT_TIMEOUT
            finally:
                # Also after a normal exit: nothing of the workload may outlive the server.
                stop_workload(child,server)
        finally:
            listener.close()
            # A control verb in progress ends first: the server is removed in a known state.
            with lock: server.remove()

if __name__=='__main__':
    try: child_timeout,docker,command=parse_arguments(sys.argv[1:])
    except Usage as usage:
        print(f'with-owned-clickhouse: {usage}',file=sys.stderr)
        sys.exit(EXIT_USAGE)
    termination=Termination()
    try:
        status=main(termination,child_timeout,docker,command)
        termination.check()
    except Usage as usage:
        print(f'with-owned-clickhouse: {usage}',file=sys.stderr)
        status=EXIT_USAGE
    except Terminated as terminated:
        status=128+terminated.signum
    sys.exit(status)
