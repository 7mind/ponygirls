#!/usr/bin/env python3
"""Runs a list of jobs of the student unit, each GPU job on GPUs of a given set (one job a GPU at a time, a GPU
taken only when nvidia-smi shows no memory in use on it), the other jobs without a GPU, each after the jobs it names.
A GPU job takes one GPU, or as many as its "gpus" says (a model that is loaded on two). Every job runs through
env/gpu.sh or env/cpu.sh, which write logs/<name>.log and logs/<name>.status. A failed job stops the queue:
running jobs finish, nothing new starts. The queue's own lines go to <status file>.

The queue claims its list before it reads the list or a job's status. The claim is of the list, not of the name
the list was given by: the argument is resolved first (os.path.realpath; a symbolic link to a list is the same
list), and the claim is the directory <the resolved file>.claim, which the queue creates. A queue that finds it
refuses (the creation fails if the directory exists, so of two queues started together one runs the list). The
claim ends when the queue ends, which is after the last job it started has ended; a queue that was killed leaves its
claim, and the claim is removed by hand after checking that no queue and no job of the list is running. A run has
one list at one place (stage3_jobs.py writes it there once), so the claim of the list is the claim of the run.

Usage: gpu_queue.py <jobs.json> <gpus: 1,2,...> <status file> <most CPU jobs at once>
jobs.json: [{"name": ..., "gpu": true|false, "gpus": optional number, "venv": "quality"|"vllm"|"plain", "cwd": optional, "after": [names], "argv": [script, arguments...]}]
A job whose status file already says "exit 0" is taken as done (a restarted queue goes on where it stopped).
A GPU can be added while the queue runs: write its number on a line of <status file>.gpus (the coordinator frees a
GPU; the queue then uses it from its next look, about five seconds later). A GPU is never taken away this way."""
import atexit
import json
import os
import socket
import subprocess
import sys
import threading
import time

S = "/mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark/student"
# The list itself, by whatever name it was given: its claim lies beside the resolved file, and is made before the
# list is read.
jobs_path = os.path.realpath(sys.argv[1])
gpus = sys.argv[2].split(",")
status_path = sys.argv[3]
most_cpu = int(sys.argv[4])
claim = jobs_path + ".claim"
try:
    os.mkdir(claim)
except FileExistsError:
    try:
        owner = open(os.path.join(claim, "owner")).read().strip()
    except OSError:
        owner = "its owner is not written"
    sys.exit("refused: %s is claimed (%s): a queue runs this list, or one was killed while it ran it. Check that that process is gone and that no job of the list is running "
             "(the jobs' .status files and the processes), then remove the claim's directory; a live queue's claim is not removed" % (claim, owner))
with open(os.path.join(claim, "owner"), "w") as handle:
    handle.write("gpu_queue.py, process %d on host %s, since %s\n" % (os.getpid(), socket.gethostname(), time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())))


def release():
    os.remove(os.path.join(claim, "owner"))
    os.rmdir(claim)


atexit.register(release)
jobs = json.load(open(jobs_path))
lock = threading.Lock()
done, failed, running = set(), set(), {}
free_gpus = list(gpus)
cpu_running = [0]


def note(text):
    with open(status_path, "a") as handle:
        handle.write("%s %s\n" % (time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), text))


def exit_of(name):
    path = os.path.join(S, "logs", name + ".status")
    if not os.path.exists(path):
        return None
    lines = [line for line in open(path).read().splitlines() if line.startswith("exit ")]
    return int(lines[-1].split()[1]) if lines else None


def gpu_free(gpu):
    out = subprocess.run(["nvidia-smi", "--query-gpu=memory.used", "--format=csv,noheader,nounits", "-i", gpu], capture_output=True, text=True).stdout.strip()
    return out == "0"


def run(job, gpu):
    """Runs one job; `gpu`: None, or the GPUs it has, comma-separated."""
    name = job["name"]
    environment = dict(os.environ)
    if job.get("cwd"):
        environment["GPU_CWD"] = job["cwd"]
    while True:
        if gpu is not None:
            while not all(gpu_free(one) for one in gpu.split(",")):
                time.sleep(15)
            command = ["bash", S + "/env/gpu.sh", name, gpu, job["venv"]] + job["argv"]
        elif job["venv"] == "plain":
            command = ["bash", S + "/plan/detached.sh", name, "env", "PYTHONDONTWRITEBYTECODE=1", "TMPDIR=" + S + "/tmp", "python3"] + job["argv"]
        else:
            command = ["bash", S + "/env/cpu.sh", name, job["venv"]] + job["argv"]
        subprocess.run(command, env=environment, cwd=job.get("cwd") if gpu is None and job.get("cwd") else S + "/tmp")
        code = exit_of(name)
        if code != 75:
            break
        time.sleep(30)  # the GPU was taken between the check and the start
    with lock:
        del running[name]
        (done if code == 0 else failed).add(name)
        if gpu is not None:
            free_gpus.extend(gpu.split(","))
        else:
            cpu_running[0] -= 1
    note("%s exit %s%s" % (name, code, "" if gpu is None else " gpu " + gpu))


names = [job["name"] for job in jobs]
assert len(set(names)) == len(names), "job names must differ"
for job in jobs:
    if exit_of(job["name"]) == 0:
        done.add(job["name"])
note("queue of %d jobs on GPUs %s; %d done before" % (len(jobs), ",".join(gpus), len(done)))
pending = [job for job in jobs if job["name"] not in done]
threads = []
known_gpus = set(gpus)
while True:
    if os.path.exists(status_path + ".gpus"):
        for line in open(status_path + ".gpus").read().split():
            if line in ("1", "2", "3", "4", "5", "6", "7") and line not in known_gpus:
                known_gpus.add(line)
                with lock:
                    free_gpus.append(line)
                note("GPU %s added" % line)
    with lock:
        if failed:
            break
        if not pending and not running:
            break
        started = False
        for job in list(pending):
            if any(name not in done for name in job.get("after", [])):
                continue
            if job["gpu"]:
                needed = job.get("gpus", 1)
                if needed > len(known_gpus):
                    note("%s needs %d GPUs and the queue has %d" % (job["name"], needed, len(known_gpus)))
                    failed.add(job["name"])
                    break
                if len(free_gpus) < needed:
                    continue
                gpu = ",".join(free_gpus.pop(0) for _ in range(needed))
            else:
                if cpu_running[0] >= most_cpu:
                    continue
                gpu = None
                cpu_running[0] += 1
            pending.remove(job)
            running[job["name"]] = gpu
            thread = threading.Thread(target=run, args=(job, gpu))
            thread.start()
            threads.append(thread)
            started = True
    if not started:
        time.sleep(5)
for thread in threads:
    thread.join()
note("queue ended: %d done, %d failed (%s), %d not started" % (len(done), len(failed), ",".join(sorted(failed)), len(pending)))
sys.exit(1 if failed or pending else 0)
