"""Files of the benchmark's private data directory: written whole, under a temporary name, and read back.

The data directory is on a file system where a file just written can read back empty while other processes walk the
tree; a file whose length on reading back is not the length written is an error, not a file.
"""

import json
import os
import socket
import stat
import time

# JSON is written with every character beyond ASCII escaped: a transcript can hold half of a surrogate pair, which
# has an escape and no UTF-8 encoding.

PRIVATE_DIRECTORY_MODE = 0o700


def require_data_dir(path):
    """The data directory's real path. Refused unless it exists, belongs to this user and has mode 0700: private
    text is written under it."""
    real = os.path.realpath(path)
    status = os.stat(real)
    if not stat.S_ISDIR(status.st_mode) or status.st_uid != os.getuid() or stat.S_IMODE(status.st_mode) != PRIVATE_DIRECTORY_MODE:
        raise SystemExit("refused: the data directory must be a directory of this user with mode 0700")
    return real


def run_name(name):
    """The name of a run, refused unless it is exactly one path component. A run is named, not located: a path in
    the name's place (an absolute one, or one that climbs with "..") would put what a tool reads and writes of the
    run somewhere else than under its data directory's runs/."""
    if not name or name in (".", "..") or "/" in name or os.sep in name:
        raise SystemExit("refused: a run's name is one path component, not %r" % name)
    return name


def write_bytes(path, data):
    """Replaces `path` by `data` atomically and confirms that it reads back with the same length."""
    temporary = "%s.tmp-%d" % (path, os.getpid())
    with open(temporary, "wb") as handle:
        handle.write(data)
        handle.flush()
        os.fsync(handle.fileno())
    os.replace(temporary, path)
    with open(path, "rb") as handle:
        read_back = len(handle.read())
    if read_back != len(data):
        raise OSError("%s: wrote %d bytes, read back %d" % (path, len(data), read_back))


def write_json(path, value):
    write_bytes(path, (json.dumps(value, indent=1) + "\n").encode("ascii"))


def write_lines(path, values):
    write_bytes(path, "".join(json.dumps(value) + "\n" for value in values).encode("ascii"))


def read_json(path):
    with open(path, "rb") as handle:
        return json.loads(handle.read())


def read_lines(path):
    """The values of a JSON-lines file; of a file that does not exist, none."""
    if not os.path.exists(path):
        return []
    with open(path, "rb") as handle:
        return [json.loads(line) for line in handle if line.strip()]


def required_lines(path):
    """The values of a JSON-lines file that must exist. read_lines answers an empty list for a file that is not
    there; where a table that is not there would be read as a table without lines (an exclusion table, a table of
    queries), this is the reader: a missing file is a refusal that names it."""
    if not os.path.isfile(path):
        raise SystemExit("refused: %s is not there" % path)
    return read_lines(path)


def required_json(path):
    """The value of a JSON file that must exist: a missing file is a refusal that names it."""
    if not os.path.isfile(path):
        raise SystemExit("refused: %s is not there" % path)
    return read_json(path)


def counted_lines(path, count, said_by):
    """The values of a table that must exist and hold as many lines as the record of the run that wrote it says
    (`count`, read from `said_by`): an empty table is taken only where its record says that none was written."""
    lines = required_lines(path)
    if not isinstance(count, int) or isinstance(count, bool) or len(lines) != count:
        raise SystemExit("refused: %s holds %d lines and %s says %s" % (path, len(lines), said_by, count))
    return lines


def claim(path, what):
    """Makes an exclusive claim, or refuses. The claim is a directory that this call creates, and the creation
    fails if the directory exists: one operation of the file system, also of the shared one the benchmark's data is
    on, so that of several processes that try, one makes it. The claim says who made it (owner.json: what for, the
    host, the process, the time). A claim that exists is never taken over, by whatever process made it or left it:
    the refusal names it and what to check before it is removed by hand."""
    try:
        os.mkdir(path)
    except FileExistsError:
        try:
            owner = read_json(os.path.join(path, "owner.json"))
        except (OSError, ValueError):
            owner = {}  # the claim was made this instant, or its maker died before it wrote who it is
        raise SystemExit("refused: %s is claimed (%s; process %s on host %s, since %s). If the job that made the claim died, check that that process is gone and that what the claim "
                         "protects is whole, then remove the claim's directory; a live job's claim is not removed" % (
                             path, owner.get("what", "its owner is not written"), owner.get("pid", "?"), owner.get("host", "?"), owner.get("at", "?")))
    write_json(os.path.join(path, "owner.json"), {"what": what, "host": socket.gethostname(), "pid": os.getpid(), "at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())})


def release(path):
    """Ends a claim that this process made."""
    os.remove(os.path.join(path, "owner.json"))
    os.rmdir(path)


def open_appended(path):
    """Opens a JSON-lines file that a run appends to and returns (its values, the handle to append with). A last
    line without its end (a run was stopped inside a write) is cut off; any other line that is not JSON is an
    error."""
    values = []
    if os.path.exists(path):
        with open(path, "rb") as handle:
            data = handle.read()
        whole = data.rfind(b"\n") + 1
        if whole != len(data):
            os.truncate(path, whole)
        values = [json.loads(line) for line in data[:whole].splitlines() if line.strip()]
    return values, open(path, "a", encoding="ascii")


def append_line(path, value):
    """Appends one value to a JSON-lines file and flushes it to the disk."""
    with open(path, "a", encoding="ascii") as handle:
        handle.write(json.dumps(value) + "\n")
        handle.flush()
        os.fsync(handle.fileno())
