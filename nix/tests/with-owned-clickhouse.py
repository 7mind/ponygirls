#!/usr/bin/env python3
"""Run a bounded test command against ONLY a new disposable ClickHouse server.
No connection argument accepted: fixtures can never select a live server.
Usage: with-owned-clickhouse.py [--child-timeout-seconds=N] [--docker] COMMAND [ARG...]; the command is stopped after N
seconds (default CHILD_TIMEOUT_SECONDS, at most MAX_CHILD_TIMEOUT_SECONDS) with exit EXIT_TIMEOUT.

Without --docker the server is a process of the binary named by CLICKHOUSE_BIN (the flake's nixpkgs build: Nix checks and
the pinned shell), started without ClickHouse's watchdog process before it: embedded configuration, loopback ports chosen
here, data and logs in a private temporary directory, killed and removed at the end. With --docker it is a container of
the official image of the same version, named ponygirls-ch-test-<token>, published on 127.0.0.1 only, with memory and CPU
limits and no host mount, removed with its volume at the end; only a container that carries this run's label is ever
stopped or removed.

The loopback ports chosen here (the native server's HTTP port and the four others of the embedded configuration; the one
port a container is published on) are numbers the kernel gives to no socket by itself: they lie outside its range of
automatic ports (PORT_RANGE_FILE, read at each run), in PORT_BAND where that is outside the range, above both once
PORT_BAND has none to give. Each is held by this process against other fixtures until it ends, bound once on 127.0.0.1
before it is handed out, and handed out once (free_port). So the server finds its ports free after every `kill`, and two
fixtures that run at once never get the same number. Where the host leaves no such number the run ends with exit
EXIT_USAGE and a line that says so. The ports and the kernel's range are named on standard error at the start. What is
said of the ports holds while the kernel's range stays as this run read it at its start.

A `start` can fail here with "the server ended while starting" and the end of the server's log. Two lines
of that log name what the ports above and the launch without the watchdog prevent: `Listen [127.0.0.1]:<port> failed: …
Address already in use` (another socket was given one of the server's ports: a port of the kernel's range) and `Cannot
lock file …/data/status. Another server instance in same directory is already running` (the killed server had not ended
when `kill` answered: `kill` had waited for the watchdog before it).

The command gets, either way:
  CLICKHOUSE_TEST_URL            http://127.0.0.1:<port>, the server's HTTP interface
  CLICKHOUSE_TEST_USER           the user to name
  CLICKHOUSE_TEST_PASSWORD_FILE  a file that holds that user's password (--docker only: the image requires one)
  CLICKHOUSE_TEST_CONTROL        an executable: `kill` ends the server with SIGKILL and exits 0 only when the server has
                                 ended (nothing of it holds the data directory or a port: a `start` may follow at once),
                                 `start` starts it again on the same data and the same ports and exits 0 only once it
                                 answers; each exits 0 only when it has read `ok`. When its wait for the command is over
                                 (the command has exited, its time has passed, SIGTERM or SIGINT has come) the wrapper
                                 marks itself as ending, under the lock of the verbs (ControlGate). A verb reaches the
                                 server only if it took that lock before the mark, and the marking waits for a verb that
                                 holds the lock: such a verb ends first, whatever its end (the server started or killed;
                                 or a failure, which a `kill` of a server that is not running is, and which a `start`
                                 can be after it has launched the server), also where it came after the command's exit.
                                 A verb that takes the lock after the mark is refused by the gate ("the fixture is
                                 ending") and cannot start or kill the server. Of answers nothing is promised while the
                                 wrapper ends: it does not wait for the thread that answers, so any answer can be lost
                                 (an `ok`, a failure's reason, the refusal), also for a request already read, and a
                                 request not yet read may never be read. A missing answer does not say whether the
                                 request reached the server, nor what it did there. The executable exits 0 only when it
                                 has read `ok`; otherwise its status is not 0, as when it printed a reason it read, "no
                                 answer from the fixture" or its usage, ended on an error of its socket (such as a
                                 reset, a refused connection or no socket) or on its own bound (CONTROL_SECONDS for each
                                 wait on the socket), or was ended by a signal, as the wrapper's stop of the workload
                                 can end one that still runs (it has not exited then: its wait status names the signal)
  PONYGIRLS_OWNED_CLICKHOUSE_ROOT  the private directory; its file .owned-test-only names the marker and the URL
"""
import contextlib
import ctypes
import errno
import os
from pathlib import Path
import random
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
# In the native server's environment, as the provider's launcher has it (nix/clickhouse/provider.py): no watchdog.
# Started as it is here, without a terminal, ClickHouse otherwise forks, and the process that was started only watches
# its child, the server: this wrapper would signal both and wait for the watchdog, and nobody would wait for the server.
SERVER_ENVIRONMENT={'CLICKHOUSE_WATCHDOG_ENABLE':'0'}
# The kernel's range of automatic ports, first and last: its numbers go to any socket bound to port 0 and to any outgoing
# connection, at any time. A port chosen there is some day another socket's when the server binds it, again, after a `kill`.
PORT_RANGE_FILE='/proc/sys/net/ipv4/ip_local_port_range'
# Where the server's ports come from when the kernel's range leaves it free, as its default (32768..60999) does. No
# number below it is ever handed out: it is above the privileged ports, above the thousands in which most daemons have
# their default ports (ClickHouse's own 8123, 9000, 9004, 9005 and 9009 among them) and above every port that fetch
# refuses to connect to (the highest is 10080; the lane of Haystack's transport suite reaches the server by Node's
# fetch). It ends below 30000, from where Kubernetes and Docker Swarm publish ports by default.
PORT_BAND=range(20000,30000)
PORTS_END=65536
# A fixture holds a port number by a socket bound to this abstract Unix name followed by the number.
PORT_HOLD='ponygirls-owned-clickhouse-port-'
# The numbers handed out in this run, each with the socket that holds it until the process ends.
HELD_PORTS={}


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
    """Inherited orphans are children of the wrapper once they exit; the child and the server are left to Popen.
    `excluded` names the server as it is when the scan begins: no control verb may start another meanwhile, which is
    why the wrapper closes the gate of the verbs before it stops the workload."""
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


def automatic_ports():
    """(first, last) of the numbers the kernel hands out by itself, as this run finds them: PORT_RANGE_FILE holds two
    decimal numbers with 1 <= first <= last < PORTS_END. Whatever else it holds is refused with what was found: the
    kernel writes nothing else, and no port is chosen from a range that was not understood."""
    try: found=Path(PORT_RANGE_FILE).read_bytes()
    except OSError as failure: raise Usage(f'the kernel\'s range of automatic ports cannot be read: {failure}')
    fields=found.split()
    # Digits and nothing else: no sign, no other notation, no other script. int() refuses more digits than it reads.
    try: first,last=map(int,fields) if len(fields)==2 and all(map(bytes.isdigit,fields)) else (0,0)
    except ValueError: first=last=0
    if not 1<=first<=last<PORTS_END:
        raise Usage(f'the kernel\'s range of automatic ports cannot be read: {PORT_RANGE_FILE} holds {found[:64]!r}{"..." if len(found)>64 else ""}, '
            f'not two decimal numbers "first last" with 1 <= first <= last <= {PORTS_END-1}')
    return first,last


def free_port():
    """A loopback port for this run's server, which binds it later and again after every `kill`. What holds:
    - The number is outside the kernel's range of automatic ports as read now, so no socket gets it without naming it:
      from PORT_BAND where that is outside the range, and from above both once PORT_BAND has none to give.
    - This process holds the number until it ends, by a socket bound to the abstract Unix name PORT_HOLD+number: another
      fixture is refused that name and passes the number over, also while this run's server is away. The name lives
      and ends with the socket: the kernel closes it with the process however that ends (SIGKILL too), no file stays
      behind, and a name is one per network namespace, as a port is. The server is given no setting for this.
    - Only the holder of the name binds the number, once, on 127.0.0.1, to learn that nothing has it now (without
      SO_REUSEADDR: a number that an earlier server's closed connections still hold is passed over too): no fixture's
      test meets another fixture's server. The numbers are tried in random order, none is handed out twice in a run.
    Raises Usage when no number is left; the kernel's own choice (port 0) is never taken instead."""
    first,last=automatic_ports()
    rooms=([port for port in PORT_BAND if not first<=port<=last],range(max(last+1,PORT_BAND.stop),PORTS_END))
    elsewhere,refused,reason=0,0,None
    for room in rooms:
        for port in random.sample(room,len(room)):
            if port in HELD_PORTS: continue
            hold=socket.socket(socket.AF_UNIX)
            try: hold.bind('\0'+PORT_HOLD+str(port))
            except OSError as failure:
                hold.close()
                if failure.errno!=errno.EADDRINUSE: raise
                elsewhere+=1
                continue
            try:
                with socket.socket() as probe: probe.bind(('127.0.0.1',port))
            except OSError as failure:
                hold.close()
                refused,reason=refused+1,failure.strerror
                continue
            HELD_PORTS[port]=hold
            return port
    raise Usage(f'no loopback port for the server: the kernel hands out {first}..{last} by itself ({PORT_RANGE_FILE}), and of the '
        f'{sum(map(len,rooms))} numbers the fixture takes ({PORT_BAND.start}..{PORT_BAND.stop-1} outside that range, then those above both) none is '
        f'left: {len(HELD_PORTS)} are this run\'s, {elsewhere} held by other fixtures, {refused} refused by a bind on 127.0.0.1'
        +(f' (the last: {reason})' if refused else ''))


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
    Started by start(), the child is the server itself (SERVER_ENVIRONMENT), so a wait for the child is a wait for the
    server: it returns when the server's last thread has ended, and by then the server holds neither the lock of its
    data directory (data/status) nor a socket. That is what kill() rests on; a subclass with a start of its own has it
    only if it starts the server the same way.
    The server's pid, and with it the id of its process group, is this wrapper's exactly while the child is unreaped:
    an unreaped child keeps its pid whatever its state. Once it was reaped the number can belong to any process, so
    the group is signalled, and the pid named at all, only before that. Popen alone reaps the child: reap_orphans is
    told of the server and leaves it out, and it runs only while the wrapper ends, when no control verb can start
    another server that it was not told of (ControlGate)."""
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
        self.process=subprocess.Popen(arguments,cwd=self.data,env=dict(os.environ,**SERVER_ENVIRONMENT),stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,start_new_session=True)

    def unreaped(self):
        """Popen sets returncode when it reaps the child, and nothing else here reaps it: reap_orphans leaves out the
        server it is told of, and while it runs there is no other (ControlGate)."""
        return self.process is not None and self.process.returncode is None

    def running(self): return self.process is not None and self.process.poll() is None

    def processes(self): return {self.process.pid} if self.unreaped() else set()

    def kill(self):
        """Returns when the child has ended. Started by start() that is the server: nothing of it holds the data
        directory or a port then, and a start may follow at once."""
        # The session is the server's own: SIGKILL reaches the server and whatever it forked, and nothing else. What it
        # forked gets the signal with it and is waited for by nobody.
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
            # The suites make users of their own (a collection pass as a user without what its deletes need): the image's
            # default user manages access only when the container is started so. The native server's does by itself.
            environment.write_text(f'CLICKHOUSE_PASSWORD={self.password.read_text().strip()}\nCLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT=1\n')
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
        # Answers when the container has stopped: every process in it has ended, the server among them.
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


class ControlGate:
    """The control verbs' way to the server: one at a time (the lock), and none after end() has set the mark `ending`.
    verb() calls Server.control only under the lock and only where it found the mark unset; end() sets the mark under
    the same lock. So when end() has returned, no call of Server.control through this gate is in progress and none
    begins: a verb that held the lock has ended first, whatever its end (the server started or killed; or a failure,
    which a `kill` of a server that is not running is, and which a `start` can be after it has launched the server),
    and a verb that takes the lock later is refused ("the fixture is ending") without reaching the server, also one
    whose connection was accepted or lay queued before. The mark is the cutoff: not what led to it (such as the
    command's exit, its time or a signal: a verb that takes the lock after the command's exit and before the mark
    reaches Server.control like any other), and not whether a caller is answered, which is the serving thread's matter
    (serve_control). main calls end() before its first scan for the workload's processes, so from that scan to the
    removal of the server the server's process is one and the same: stop_workload and reap_orphans meet no server they
    were not told of, and no verb starts a server behind the removal."""
    def __init__(self,server):
        self.server,self.lock,self.ending=server,threading.Lock(),False

    def verb(self,name):
        with self.lock:
            if self.ending: raise RuntimeError('the fixture is ending')
            self.server.control(name)

    def end(self):
        with self.lock: self.ending=True


def serve_control(listener,gate):
    """One verb per connection; its answer is `ok` or the reason.
    The thread is a daemon, and the wrapper does not wait for it. Closing the listener need not wake it where it waits
    in accept or reads a connection: it returns where a later accept fails on the closed listener, and is otherwise
    left behind when the process exits. So an answer may never be sent, and a missing answer does not say whether the
    request reached the server, nor what it did there: a verb that took the gate's lock before the mark has ended by
    the time ControlGate.end() returns, with the server started or killed or with a failure, and its answer can be
    lost as a refusal can; a verb that did not take the lock before the mark cannot have started or killed the server.
    A connection that is queued or not yet read when the process exits gets no answer. The read of a connection has no
    bound of its own: a peer that connects and sends no line can hold the thread until it sends one or closes. A
    caller queued behind it is not served meanwhile; while it waits it can run into the control command's own bound
    (CONTROL_SECONDS for each wait on its socket), and it can get no answer or an error of its socket when the wrapper
    ends."""
    while True:
        try: connection,_=listener.accept()
        except OSError: return
        with connection:
            try:
                gate.verb(connection.makefile().readline().strip())
                answer='ok'
            except Exception as failure:  # a failure's reason is the answer to send
                answer='failed: '+' '.join(str(failure).split())
            with contextlib.suppress(OSError): connection.sendall((answer+'\n').encode())


def main(termination,child_timeout,docker,command):
    os.umask(0o077)
    binary=os.environ.get('CLICKHOUSE_BIN')
    if not docker and not binary: raise Usage('CLICKHOUSE_BIN must name the clickhouse binary (nix develop .#backend), or pass --docker')
    with tempfile.TemporaryDirectory(prefix='ponygirls-owned-ch-') as name:
        root=Path(name)
        server=DockerServer(root) if docker else NativeServer(root,binary)
        print(f'with-owned-clickhouse: ports {" ".join(map(str,HELD_PORTS))} on 127.0.0.1 (HTTP first), held by this run, outside the '
            f'kernel\'s automatic ports {"..".join(map(str,automatic_ports()))}',file=sys.stderr,flush=True)
        (root/'.owned-test-only').write_text(f'{MARKER} {server.url}\n')
        gate=ControlGate(server)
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
            threading.Thread(target=serve_control,args=(listener,gate),daemon=True).start()
            env=dict(os.environ,CLICKHOUSE_TEST_URL=server.url,CLICKHOUSE_TEST_CONTROL=str(control),PONYGIRLS_OWNED_CLICKHOUSE_ROOT=str(root))
            env.pop('CLICKHOUSE_TEST_PASSWORD_FILE',None)
            env.update(server.environment())
            child=subprocess.Popen(command,env=env,start_new_session=True)
            try:
                with termination.interruptible():
                    try: return child.wait(timeout=child_timeout)
                    except subprocess.TimeoutExpired: return EXIT_TIMEOUT
            finally:
                # The wait is over here, whatever ended it: the command's exit, its time, TERM or INT. end() waits for
                # a control verb that holds the gate's lock, then marks the wrapper as ending, and from its return
                # none reaches the server (ControlGate): the server whose processes stop_workload leaves alone is the
                # one that is removed below.
                gate.end()
                # Also after a normal exit: nothing of the workload may outlive the server.
                stop_workload(child,server)
        finally:
            # Also where the command was never waited for (as after a first start that failed or was interrupted):
            # end() here too, so that no call of Server.control is in progress and none begins when the server is
            # removed, and nothing starts another behind that.
            gate.end()
            listener.close()
            server.remove()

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
