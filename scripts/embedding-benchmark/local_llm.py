"""The local language model of the benchmark (the judge and the writer of synthetic queries), run in this process
with vLLM on one GPU of this host. No text leaves the process."""

import hashlib
import os

MAX_MODEL_TOKENS = 8192
GPU_MEMORY_SHARE = 0.92


def identity(model_dir):
    """What identifies the weights of a local model directory: the SHA-256 of its configuration and of the index of
    its weight files (a local copy carries no revision of a hub)."""
    out = {"directory_name": os.path.basename(os.path.normpath(model_dir))}
    for name in ("config.json", "model.safetensors.index.json"):
        with open(os.path.join(model_dir, name), "rb") as handle:
            out[name + ".sha256"] = hashlib.sha256(handle.read()).hexdigest()
    return out


class LocalModel:
    def __init__(self, model_dir):
        if os.environ.get("CUDA_VISIBLE_DEVICES", "") in ("", "0") or "," in os.environ["CUDA_VISIBLE_DEVICES"]:
            raise SystemExit("refused: CUDA_VISIBLE_DEVICES must name one GPU of 1 to 7")
        import vllm
        self.vllm = vllm
        self.version = vllm.__version__
        self.engine = vllm.LLM(model=model_dir, max_model_len=MAX_MODEL_TOKENS, gpu_memory_utilization=GPU_MEMORY_SHARE, seed=0)

    def answers(self, prompts, sampling):
        """One answer per prompt, in order; each prompt is the one user message of a conversation. An answer that was
        cut by the token bound is returned as it is."""
        parameters = self.vllm.SamplingParams(**sampling)
        outputs = self.engine.chat([[{"role": "user", "content": prompt}] for prompt in prompts], sampling_params=parameters, use_tqdm=False)
        return [output.outputs[0].text for output in outputs]
