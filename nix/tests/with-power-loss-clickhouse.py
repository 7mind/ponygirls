#!/usr/bin/env python3
"""Run a bounded test command against ONLY a new disposable ClickHouse server whose disk can lose its power.
Usage: with-power-loss-clickhouse.py [--child-timeout-seconds=N] [--evidence=DIR] COMMAND [ARG...]

The server is the one of with-owned-clickhouse.py (the binary named by CLICKHOUSE_BIN, embedded configuration, loopback
ports chosen here, killed and removed at the end), with its data on an ext4 file system that lives in one image file
and is served by lklfuse: Linux's own ext4 and block layer (the Linux Kernel Library) in a user process, mounted
through FUSE. What that kernel has not written to the image exists in the memory of that process only. Taking the
power away is SIGKILL for that process and then for the server: the image keeps the blocks that were written, as a
disk does, and the next mount replays the journal, as after a power loss. The switch preloaded into lklfuse
(power-loss/blockcut.c) makes the moment exact: the cut comes at a chosen write of the image, of which it can leave a
torn write. The image is a disk without a write cache: the kernel inside sends it no flush, and a write that
completed is on it.

PONYGIRLS_POWER_LOSS_TOOLS names the directory of nix/tests/power-loss/tools.nix (the pinned shell sets it). The host
needs /dev/fuse and a setuid fusermount3; the image is kept in memory (/dev/shm) when that exists. The file system
process and the server end with this process, however it ends; what a run that was killed left, its mount and its
directory, is removed by the next run, once its owner is gone. (Not auto_unmount: its helper outlives the file system
process and took the next mount of the same place away, once in 112 cuts.)

The command gets what with-owned-clickhouse.py gives (CLICKHOUSE_TEST_URL, CLICKHOUSE_TEST_USER,
CLICKHOUSE_TEST_CONTROL, PONYGIRLS_OWNED_CLICKHOUSE_ROOT) and
  PONYGIRLS_POWER_LOSS_SOCKET    the control socket: one line `VERB [ARG...]`, answered `ok [VALUES]` or `failed: REASON`
  PONYGIRLS_POWER_LOSS_LOGS      the directory of the logs, outside the disk: server.<n>.log of the n-th start, lklfuse.<n>.log of the n-th mount
  PONYGIRLS_POWER_LOSS_EVIDENCE  the directory given by --evidence, when one was given
Verbs: kill, start (as the owned server's); counters; cut (the power goes now); arm AFTER TEAR_BYTES (the power goes
at the AFTER-th write of the image from now, of which TEAR_BYTES bytes still reach it); settle SECONDS (waits so long
for an armed cut, then disarms); start-cut MILLISECONDS (starts the server and takes the power away so long after;
answers whether the server had said that it was ready); force-restore (the flag flags/force_restore_data, what an
operator sets when a start refuses a table); keep LABEL (copies the logs and a listing of the disk to the evidence).
After a cut the file system is mounted again and the server is not running: `start` starts it and answers how many
writes of the image it made until it answered.
"""
import contextlib
import ctypes
import importlib.util
import mmap
import os
from pathlib import Path
import shutil
import signal
import socket
import stat
import struct
import subprocess
import sys
import tempfile
import threading
import time

owned_spec=importlib.util.spec_from_file_location('with_owned_clickhouse',Path(__file__).with_name('with-owned-clickhouse.py'))
owned=importlib.util.module_from_spec(owned_spec)
owned_spec.loader.exec_module(owned)

EVIDENCE_OPTION='--evidence'
IMAGE_BYTES=16<<30
KERNEL_MEGABYTES=4096
MOUNT_SECONDS=60
UNMOUNT_SECONDS=30
FUSERMOUNT_PLACES=('/run/wrappers/bin/fusermount3','/usr/bin/fusermount3','/bin/fusermount3')
# The fields of blockcut.c's struct control, in its order; kill_group is signed.
CONTROL_FIELDS=('events','writes','flushes','cut_at','tear_bytes','kill_group','fired_event','fired_kind','fired_offset','fired_length','fired_written')
CONTROL_FORMAT='<5Qq5Q'
EVENT_KINDS={1:'write',2:'flush'}
SECTOR=512
PREFIX='ponygirls-power-loss-'
OWNER='owner.pid'
PR_SET_PDEATHSIG=1
LIBC=ctypes.CDLL(None,use_errno=True)


def with_parent():
    """In a child before its exec: it is killed when the thread of the fixture that started it ends."""
    LIBC.prctl(PR_SET_PDEATHSIG,int(signal.SIGKILL),0,0,0)


def sweep(directory):
    """Removes what a killed run left: a directory of this fixture and this user whose owner's process is gone, after
    its mount, whose file system process ended with the owner. A directory of a run that lives, or of anybody else,
    is not touched."""
    for left in directory.glob(PREFIX+'*'):
        with contextlib.suppress(OSError,ValueError):
            if left.stat().st_uid!=os.getuid() or Path(f'/proc/{int((left/OWNER).read_text())}').exists(): continue
            if any(line.split()[1]==str(left/'disk') for line in Path('/proc/self/mounts').read_text().splitlines()):
                subprocess.run([fusermount(),'-u',left/'disk'],stdin=subprocess.DEVNULL,capture_output=True)
            shutil.rmtree(left)


def fusermount():
    for place in FUSERMOUNT_PLACES+tuple(filter(None,[shutil.which('fusermount3')])):
        with contextlib.suppress(OSError):
            found=os.stat(place)
            if os.geteuid()==0 or (found.st_uid==0 and found.st_mode&stat.S_ISUID): return place
    raise owned.Usage('the host needs /dev/fuse and a setuid fusermount3 (the fuse3 package of the distribution)')


class Refused(RuntimeError):
    """The file system process took the mount point and its kernel did not mount the image."""


class Disk:
    """The image, its mount and the switch. Only the lklfuse process started here is ever signalled, and only while it
    is unreaped; only the mount point made here is ever unmounted."""
    def __init__(self,root,tools,logs):
        self.root,self.tools,self.logs=root,tools,logs
        self.image=root/'disk.img'
        self.mount_point=root/'disk'
        self.shared=root/'switch'
        self.fusermount=fusermount()
        self.process=None
        self.mounts=0
        self.mount_point.mkdir()
        self.shared.write_bytes(bytes(struct.calcsize(CONTROL_FORMAT)))
        with open(self.shared,'r+b') as shared: self.control=mmap.mmap(shared.fileno(),0)

    def make(self):
        with open(self.image,'wb') as image: image.truncate(IMAGE_BYTES)
        # No lazy initialisation: the kernel would write the inode tables and the journal behind the test's back.
        subprocess.run([self.tools/'bin/mkfs.ext4','-q','-F','-E',f'root_owner={os.getuid()}:{os.getgid()},lazy_itable_init=0,lazy_journal_init=0',
            self.image],check=True,stdin=subprocess.DEVNULL,capture_output=True)

    def mounted(self):
        return any(line.split()[1]==str(self.mount_point) for line in Path('/proc/self/mounts').read_text().splitlines())

    def alive(self): return self.process is not None and self.process.poll() is None

    def mount(self):
        """A new file system process over what the image holds: ext4 replays its journal. Returns the seconds it took."""
        if self.mounted() or self.alive(): raise RuntimeError('the disk is mounted')
        self.control[:]=bytes(len(self.control))
        self.mounts+=1
        self.output=self.logs/f'lklfuse.{self.mounts}.log'
        environment=dict(os.environ,LD_PRELOAD=str(self.tools/'lib/libblockcut.so'),BLOCKCUT_IMAGE=str(self.image),BLOCKCUT_CONTROL=str(self.shared),
            PATH=os.path.dirname(self.fusermount)+os.pathsep+os.environ.get('PATH',''))
        started=time.monotonic()
        with open(self.output,'wb') as output:
            self.process=subprocess.Popen([self.tools/'bin/lklfuse',self.image,self.mount_point,'-f','-o',
                f'type=ext4,mb={KERNEL_MEGABYTES},uid={os.getuid()},gid={os.getgid()}'],env=environment,stdin=subprocess.DEVNULL,stdout=output,
                stderr=subprocess.STDOUT,start_new_session=True,preexec_fn=with_parent)
        while not self.mounted():
            if not self.alive() or time.monotonic()-started>MOUNT_SECONDS:
                raise RuntimeError(f'the file system did not mount within {MOUNT_SECONDS}s: {self.diagnostics()}')
            time.sleep(0.005)
        try: (self.mount_point/'data').mkdir(exist_ok=True)
        except OSError as failure:
            # The kernel inside refused the file system: its last lines say why.
            said=self.output.read_text(errors='replace').strip().splitlines()[-3:]
            raise Refused(f'{failure.strerror}: '+' | '.join(' '.join(line.split()) for line in said))
        return time.monotonic()-started

    def diagnostics(self): return ' '.join(self.output.read_text(errors='replace')[-1500:].split())

    def state(self): return dict(zip(CONTROL_FIELDS,struct.unpack_from(CONTROL_FORMAT,self.control)))

    def put(self,name,value):
        index=CONTROL_FIELDS.index(name)
        struct.pack_into('<q' if name=='kill_group' else '<Q',self.control,8*index,value)

    def arm(self,after,tear_bytes,group):
        if after<1 or tear_bytes%SECTOR: raise RuntimeError('arm AFTER>=1 TEAR_BYTES(whole sectors)')
        for name,value in (('tear_bytes',tear_bytes),('kill_group',group)): self.put(name,value)
        events=self.state()['events']
        self.put('cut_at',events+after)
        return events

    def kill(self):
        if self.process is not None and self.process.returncode is None:
            with contextlib.suppress(ProcessLookupError): self.process.kill()
            self.process.wait()

    def unmount(self):
        """After the file system process ended. The mount point stays busy while the server's processes are being reaped."""
        deadline=time.monotonic()+UNMOUNT_SECONDS
        while self.mounted():
            done=subprocess.run([self.fusermount,'-u',self.mount_point],stdin=subprocess.DEVNULL,capture_output=True,text=True)
            if done.returncode!=0 and self.mounted() and time.monotonic()>deadline: raise RuntimeError(f'the disk could not be unmounted: {done.stderr.strip()}')
            if done.returncode!=0: time.sleep(0.02)


class PowerLossServer(owned.NativeServer):
    """The owned native server with its data on the disk and a log file per start, outside the disk."""
    def __init__(self,root,binary,disk,logs):
        owned.Server.__init__(self,root)
        self.binary,self.disk,self.logs=binary,disk,logs
        self.data=disk.mount_point/'data'
        self.others=[owned.free_port() for _ in owned.NATIVE_OTHER_PORTS]
        self.process=None
        self.starts=0
        self.cuts=0
        self.checks=0
        self.evidence=None

    def start(self):
        self.starts+=1
        log=self.logs/f'server.{self.starts}.log'
        arguments=[self.binary,'server','--',f'--path={self.data}/',f'--http_port={self.port}','--listen_host=127.0.0.1','--logger.level=information',
            f'--logger.log={log}',f'--logger.errorlog={self.logs}/server.{self.starts}.err.log','--logger.console=0']
        arguments+=[f'--{name}={port}' for name,port in zip(owned.NATIVE_OTHER_PORTS,self.others)]
        self.process=subprocess.Popen(arguments,cwd=self.data,stdin=subprocess.DEVNULL,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,start_new_session=True,
            preexec_fn=with_parent)

    def wait_ready(self):
        deadline=time.monotonic()+owned.READY_SECONDS
        while time.monotonic()<deadline:
            if not self.disk.alive(): raise RuntimeError('the power went while the server was starting')
            if not self.running(): raise RuntimeError(f'the server ended while starting: {self.diagnostics()}')
            if self.answers(): return
            time.sleep(owned.POLL_SECONDS)
        raise RuntimeError(f'the server did not answer within {owned.READY_SECONDS}s: {self.diagnostics()}')

    def diagnostics(self):
        log=self.logs/f'server.{self.starts}.err.log'
        return ' '.join(log.read_text(errors='replace')[-3000:].split()) if log.exists() else '(no server log)'

    def group(self): return self.process.pid if self.unreaped() else 0

    def after_cut(self):
        """The power is gone: the file system process has ended. The server ends, the disk is mounted again; returns
        the seconds of the mount. When the kernel refuses the image (a write torn inside a commit block of the
        journal leaves a transaction that ext4 calls corrupt), e2fsck is run on it, as on a machine that does not
        come up, and what the kernel and e2fsck said is added to the answer and kept beside the logs."""
        self.kill()
        self.disk.kill()
        self.disk.unmount()
        self.cuts+=1
        try: return f'{self.disk.mount():.3f}'
        except Refused as refused:
            self.disk.kill()
            self.disk.unmount()
            self.checks+=1
            done=subprocess.run([self.disk.tools/'bin/e2fsck','-f','-y',self.disk.image],stdin=subprocess.DEVNULL,capture_output=True,text=True)
            report=f'{refused}\n\ne2fsck -f -y, exit {done.returncode}:\n{done.stdout}{done.stderr}'
            (self.logs/f'e2fsck.{self.checks}.log').write_text(report)
            if self.evidence is not None: (self.evidence/f'e2fsck.{self.checks}.log').write_text(report)
            if done.returncode>=4: raise RuntimeError(f'the file system does not mount ({refused}) and e2fsck did not repair it (exit {done.returncode})')
            return f'{self.disk.mount():.3f} after the kernel refused the file system ({refused}) and e2fsck repaired it (exit {done.returncode})'

    def control(self,line):
        verb,*arguments=line.split()
        if verb in owned.CONTROL_VERBS and not arguments:
            started,before=time.monotonic(),self.disk.state()['events']
            super().control(verb)
            return f'starts={self.starts} seconds={time.monotonic()-started:.3f} writes={self.disk.state()["events"]-before}' if verb=='start' else ''
        if verb=='start-cut' and len(arguments)==1:
            if self.running() or not self.disk.alive(): raise RuntimeError('the server is running, or the disk has no power')
            before=self.disk.state()['events']
            self.start()
            time.sleep(int(arguments[0])/1000)
            writes=self.disk.state()['events']-before
            self.disk.kill()
            mount=self.after_cut()
            log=self.logs/f'server.{self.starts}.log'
            answered=int(log.exists() and 'Ready for connections' in log.read_text(errors='replace'))
            return f'writes={writes} answered={answered} mount={mount}'
        if verb=='force-restore' and not arguments:
            (self.data/'flags').mkdir(exist_ok=True)
            (self.data/'flags'/'force_restore_data').touch()
            return ''
        if verb=='counters' and not arguments:
            state=self.disk.state()
            return ' '.join(f'{name}={state[name]}' for name in ('events','writes','flushes'))
        if verb=='cut' and not arguments:
            if not self.disk.alive(): raise RuntimeError('the disk has no power')
            state=self.disk.state()
            self.disk.kill()
            return f'events={state["events"]} flushes={state["flushes"]} mount={self.after_cut()}'
        if verb=='arm' and len(arguments)==2:
            return f'events={self.disk.arm(*map(int,arguments),self.group())}'
        if verb=='settle' and len(arguments)==1:
            deadline=time.monotonic()+float(arguments[0])
            while self.disk.alive() and time.monotonic()<deadline: time.sleep(0.001)
            if self.disk.alive():
                self.disk.put('cut_at',0)
                time.sleep(0.01)
                if self.disk.alive(): return 'disarmed'
            state=self.disk.state()
            if state['fired_event']==0: raise RuntimeError(f'the file system process ended by itself: {self.disk.diagnostics()}')
            fired=' '.join(f'{name[6:]}={state[name]}' for name in ('fired_event','fired_offset','fired_length','fired_written'))
            return f'fired {fired} kind={EVENT_KINDS[state["fired_kind"]]} mount={self.after_cut()}'
        if verb=='keep' and len(arguments)==1 and self.evidence is not None:
            kept=self.evidence/arguments[0]
            (kept/'logs').mkdir(parents=True,exist_ok=True)
            # The last start's log and the one before it, and the file system's of the last mount.
            for log in [self.logs/f'server.{start}{kind}.log' for start in (self.starts-1,self.starts) for kind in ('','.err')]+[self.disk.output]:
                if log.exists(): shutil.copy(log,kept/'logs')
            if self.disk.alive():
                listing=subprocess.run(['find',self.disk.mount_point,'-printf','%y %s %P\\n'],stdin=subprocess.DEVNULL,capture_output=True,text=True)
                (kept/'disk-listing.txt').write_text(listing.stdout)
            return str(kept)
        raise RuntimeError(f'unknown verb {line!r}')


def serve(listener,server,lock):
    """One line per connection, answered `ok [values]` or with the reason. Ends when the listener is closed."""
    while True:
        try: connection,_=listener.accept()
        except OSError: return
        with connection:
            try:
                line=connection.makefile().readline().strip()
                with lock: answer=('ok '+server.control(line)).strip()
            except Exception as failure:  # the reason goes to the caller
                answer='failed: '+' '.join(str(failure).split())
            with contextlib.suppress(OSError): connection.sendall((answer+'\n').encode())


CONTROL_CLIENT='''#!{python}
import socket,sys
with socket.socket(socket.AF_UNIX) as fixture:
    fixture.settimeout({seconds})
    fixture.connect({address!r})
    fixture.sendall((' '.join(sys.argv[1:])+'\\n').encode())
    answer=fixture.makefile().readline().strip()
if not answer.startswith('ok'): sys.exit(answer or 'no answer from the fixture')
print(answer[3:])
'''


def mechanism(server,report):
    """What the disk loses, shown on plain files before the server's first start: the test's premise. Raises when the
    disk does not lose what was not synced, or loses what was."""
    disk=server.disk
    base=disk.mount_point/'mechanism'
    old,new=b'A'*8192,b'B'*8192
    def write(name,data,sync):
        descriptor=os.open(base/name,os.O_CREAT|os.O_WRONLY,0o600)
        try:
            os.write(descriptor,data)
            if sync: os.fsync(descriptor)
        finally: os.close(descriptor)
    def sync_directory(path):
        descriptor=os.open(path,os.O_RDONLY|os.O_DIRECTORY)
        try: os.fsync(descriptor)
        finally: os.close(descriptor)
    def size(name): return (base/name).stat().st_size if (base/name).exists() else None
    def expect(what,found,wanted):
        report(f'mechanism: {what}: {found!r}')
        if found!=wanted: raise RuntimeError(f'the mechanism is not what the test assumes: {what}: found {found!r}, expected {wanted!r}')
    base.mkdir()
    write('unsynced',old,False)
    write('grown',old[:4096],True)
    with open(base/'grown','ab') as grown: grown.write(old[:4096])
    write('torn',old,True)
    write('cached',old,True)
    write('moved-from',old,True)
    (base/'late-tmp').mkdir()
    write('late-tmp/data',old,True)
    (base/'part-tmp').mkdir()
    write('part-tmp/data',old,True)
    os.rename(base/'part-tmp',base/'part')
    # The last sync of anything before the cut is this one, of the renamed directory itself: no sync of a file follows
    # that could have committed the rename in its place.
    sync_directory(base/'part')
    # Nothing below is followed by a sync of anything.
    os.rename(base/'late-tmp',base/'late')
    os.rename(base/'moved-from',base/'moved-to')
    write('late-file',old,False)
    server.control('cut')
    expect('a file written and not synced, created before another file was synced: its size after the cut',size('unsynced'),0)
    expect('a file synced at 4096 bytes and grown to 8192 without a sync: its size',size('grown'),4096)
    expect('a synced file renamed with no sync after the rename: the old name is there',size('moved-from'),8192)
    expect('  and the new name',size('moved-to'),None)
    expect('a directory whose file was synced, renamed and then synced itself, the last sync before the cut (as a part of a table with fsync_part_directory): the file under the new name',size('part/data'),8192)
    expect('the same without the sync of the renamed directory (fsync_after_insert alone): the file under the new name',size('late/data'),None)
    expect('  and under the temporary name',size('late-tmp/data'),8192)
    expect('a file created after the last sync and not synced',size('late-file'),None)
    # A write in flight, torn: the first event after the file's block is rewritten in place and synced.
    descriptor=os.open(base/'torn',os.O_WRONLY)
    os.pwrite(descriptor,new,0)
    server.control(f'arm 1 {SECTOR}')
    with contextlib.suppress(OSError): os.fsync(descriptor)
    with contextlib.suppress(OSError): os.close(descriptor)
    fired=server.control('settle 10')
    report(f'mechanism: a synced file rewritten in place, the power cut at the first write of the image with {SECTOR} bytes of it kept: {fired}')
    content=(base/'torn').read_bytes()
    expect('  the file after the cut: bytes of the new content, then the old',(content.count(b'B'),content.count(b'A'),content.startswith(b'B'*SECTOR)),(SECTOR,8192-SECTOR,True))
    report(f'mechanism: flushes the file system sent to the image so far: {disk.state()["flushes"]} (a disk without a write cache: a completed write is on it)')
    expect('the synced file is whole after two cuts',(base/'part/data').read_bytes()==old,True)
    shutil.rmtree(base)
    sync_directory(disk.mount_point)


def parse(arguments):
    evidence=None
    kept=[]
    while arguments and arguments[0].startswith('--'):
        if arguments[0].startswith(EVIDENCE_OPTION+'='): evidence=Path(arguments[0].partition('=')[2]).resolve()
        else: kept.append(arguments[0])
        arguments=arguments[1:]
    timeout,docker,command=owned.parse_arguments(kept+arguments)
    if docker: raise owned.Usage('the disk that loses power is the native server\'s')
    return timeout,evidence,command


def main(termination,child_timeout,evidence,command):
    os.umask(0o077)
    binary,tools=os.environ.get('CLICKHOUSE_BIN'),os.environ.get('PONYGIRLS_POWER_LOSS_TOOLS')
    if not binary or not tools: raise owned.Usage('CLICKHOUSE_BIN and PONYGIRLS_POWER_LOSS_TOOLS must be set (nix develop .#backend)')
    if evidence is not None: evidence.mkdir(parents=True,exist_ok=True)
    memory=Path('/dev/shm')
    place=memory if memory.is_dir() and os.access(memory,os.W_OK) else Path(tempfile.gettempdir())
    sweep(place)
    with tempfile.TemporaryDirectory(prefix=PREFIX,dir=place) as name:
        root=Path(name)
        (root/OWNER).write_text(str(os.getpid()))
        logs=root/'logs'
        logs.mkdir()
        disk=Disk(root,Path(tools),logs)
        server=PowerLossServer(root,binary,disk,logs)
        server.evidence=evidence
        (root/'.owned-test-only').write_text(f'{owned.MARKER} {server.url}\n')
        lock=threading.Lock()
        address=str(root/'control.socket')
        listener=socket.socket(socket.AF_UNIX)
        listener.bind(address)
        listener.listen()
        control=root/'control'
        control.write_text(CONTROL_CLIENT.format(python=sys.executable,seconds=owned.CONTROL_SECONDS,address=address))
        control.chmod(0o700)
        if LIBC.prctl(owned.PR_SET_CHILD_SUBREAPER,1,0,0,0)!=0:
            raise OSError(ctypes.get_errno(),'prctl(PR_SET_CHILD_SUBREAPER)')
        try:
            with termination.interruptible():
                disk.make()
                disk.mount()
                lines=[]
                def report(line):
                    print(line,flush=True)
                    lines.append(line)
                try: mechanism(server,report)
                finally:
                    if evidence is not None: (evidence/'mechanism.txt').write_text('\n'.join(lines)+'\n')
                server.start()
                server.wait_ready()
            threading.Thread(target=serve,args=(listener,server,lock),daemon=True).start()
            env=dict(os.environ,CLICKHOUSE_TEST_URL=server.url,CLICKHOUSE_TEST_CONTROL=str(control),PONYGIRLS_OWNED_CLICKHOUSE_ROOT=str(root),
                PONYGIRLS_POWER_LOSS_SOCKET=address,PONYGIRLS_POWER_LOSS_LOGS=str(logs))
            env.pop('CLICKHOUSE_TEST_PASSWORD_FILE',None)
            if evidence is not None: env['PONYGIRLS_POWER_LOSS_EVIDENCE']=str(evidence)
            env.update(server.environment())
            child=subprocess.Popen(command,env=env,start_new_session=True)
            try:
                with termination.interruptible():
                    try: return child.wait(timeout=child_timeout)
                    except subprocess.TimeoutExpired: return owned.EXIT_TIMEOUT
            finally:
                owned.stop_workload(child,ServerAndDisk(server))
        finally:
            listener.close()
            with lock:
                server.remove()
                disk.kill()
                disk.unmount()


class ServerAndDisk:
    """What stop_workload leaves alone: the server's process and the file system's."""
    def __init__(self,server): self.server=server
    def processes(self):
        disk=self.server.disk.process
        return self.server.processes()|({disk.pid} if disk is not None and disk.returncode is None else set())


if __name__=='__main__':
    try: child_timeout,evidence,command=parse(sys.argv[1:])
    except owned.Usage as usage:
        print(f'with-power-loss-clickhouse: {usage}',file=sys.stderr)
        sys.exit(owned.EXIT_USAGE)
    termination=owned.Termination()
    try:
        status=main(termination,child_timeout,evidence,command)
        termination.check()
    except owned.Usage as usage:
        print(f'with-power-loss-clickhouse: {usage}',file=sys.stderr)
        status=owned.EXIT_USAGE
    except owned.Terminated as terminated:
        status=128+terminated.signum
    sys.exit(status)
