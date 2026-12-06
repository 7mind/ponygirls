"""Runs a Python script as the main program with the cuDNN attention backend turned off, as the harness's embed.py
does for every embedding: that backend fails on this host's driver, and the default implementation is exact as
well. Changes nothing of the script. Usage: without_cudnn_attention.py <script> [its arguments...]"""
import os
import runpy
import sys

import torch

torch.backends.cuda.enable_cudnn_sdp(False)
sys.argv = sys.argv[1:]
sys.path.insert(0, os.path.dirname(os.path.abspath(sys.argv[0])))
runpy.run_path(sys.argv[0], run_name="__main__")
