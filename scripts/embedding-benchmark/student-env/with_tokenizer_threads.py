"""Runs a Python script as the main program with the tokenizer's own threads turned on (the environment's launcher
turns them off; the trainer's builder tokenizes over a million passages). Changes nothing of the script.
Usage: with_tokenizer_threads.py <script> [its arguments...]"""
import os
import runpy
import sys

os.environ["TOKENIZERS_PARALLELISM"] = "true"
os.environ.setdefault("RAYON_NUM_THREADS", "16")
sys.argv = sys.argv[1:]
runpy.run_path(sys.argv[0], run_name="__main__")
