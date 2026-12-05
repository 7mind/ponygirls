"""The local language model of the benchmark (a judge, or the writer of synthetic queries), run in this process with
vLLM on the GPUs of this host that its loading options ask for. No text leaves the process.

A model's loading options say what the engine needs to load and run that model for text-only work, and nothing else.
What a judge is asked and how its answer is read (the prompt, the sampling, the parsing: benchmark_eval) is not among
them: it is the same for every judge. The options are a JSON object with exactly the keys of OPTION_KEYS:

    gpus                     how many GPUs the model is loaded on (tensor parallelism over them when more than one).
    gpu_memory_share         the share of each GPU's memory the engine may take.
    tokenizer_mode           the engine's tokenizer mode, where a model family has its own ("mistral").
    config_format            the format of the model's configuration, where a family has its own ("mistral": params.json).
    load_format              the format of the weight files, where a family has its own ("mistral": consolidated*).
    limit_mm_per_prompt      the most items of each other modality a prompt may hold; 0 switches a modality off.
    max_concurrent_sequences the most sequences the engine works on at once, where its own number is more than a
                             model's cache on the GPU can hold and the engine then refuses to start (a model with
                             a state of its own for each sequence).
    moe_backend              the engine's kernels for the experts of a mixture-of-experts model, where those it
                             picks by itself cannot be built on this host.
    chat_template_arguments  arguments of the model's chat template, to switch a model's reasoning off: a judge
                             answers within the protocol's bound of tokens, and a model that spends them thinking
                             gives no grade.

The first two are always stated. Each of the others is either stated or null; null means that the engine is not
given that argument at all (it then does what it does for the model directory by itself), which is how every model
was loaded before a judge had options.
"""

import hashlib
import json
import os

MAX_MODEL_TOKENS = 8192
ALLOWED_GPUS = ("1", "2", "3", "4", "5", "6", "7")
OPTION_KEYS = ("gpus", "gpu_memory_share", "tokenizer_mode", "config_format", "load_format", "limit_mm_per_prompt", "max_concurrent_sequences",
               "moe_backend", "chat_template_arguments")
# The engine's name of each option that goes to the engine when it is stated.
_ENGINE_NAMES = {"tokenizer_mode": "tokenizer_mode", "config_format": "config_format", "load_format": "load_format", "limit_mm_per_prompt": "limit_mm_per_prompt",
                 "max_concurrent_sequences": "max_num_seqs", "moe_backend": "moe_backend"}
# How the harness loaded every model before a judge had options: one GPU, the share of memory below, and no other
# argument. The first judge and the writer of queries (the same model) are loaded so; the first judge's options
# file says the same.
PLAIN_OPTIONS = {"gpus": 1, "gpu_memory_share": 0.92, "tokenizer_mode": None, "config_format": None, "load_format": None,
                 "limit_mm_per_prompt": None, "max_concurrent_sequences": None, "moe_backend": None, "chat_template_arguments": None}


def identity(model_dir):
    """What identifies the weights of a local model directory: the SHA-256 of its configuration and of the index of
    its weight files (a local copy carries no revision of a hub)."""
    out = {"directory_name": os.path.basename(os.path.normpath(model_dir))}
    for name in ("config.json", "model.safetensors.index.json"):
        with open(os.path.join(model_dir, name), "rb") as handle:
            out[name + ".sha256"] = hashlib.sha256(handle.read()).hexdigest()
    return out


def checked_options(options):
    """The options, refused unless they are an object with exactly the keys of OPTION_KEYS and values of their kinds."""
    def refuse(what):
        raise SystemExit("refused: a model's loading options %s" % what)
    if not isinstance(options, dict) or sorted(options) != sorted(OPTION_KEYS):
        refuse("must be an object with exactly the keys %s" % ", ".join(OPTION_KEYS))
    if type(options["gpus"]) is not int or not 1 <= options["gpus"] <= len(ALLOWED_GPUS):
        refuse("ask for a number of GPUs that is not 1 to %d" % len(ALLOWED_GPUS))
    if type(options["gpu_memory_share"]) is not float or not 0.0 < options["gpu_memory_share"] <= 1.0:
        refuse("give a share of GPU memory that is not a fraction above 0 and at most 1")
    for name in ("tokenizer_mode", "config_format", "load_format", "moe_backend"):
        if options[name] is not None and (type(options[name]) is not str or not options[name]):
            refuse("give a %s that is neither null nor a name" % name)
    limits = options["limit_mm_per_prompt"]
    if limits is not None and (not isinstance(limits, dict) or not limits or any(type(count) is not int or count < 0 for count in limits.values())):
        refuse("give limits of modalities that are neither null nor counts by modality")
    sequences = options["max_concurrent_sequences"]
    if sequences is not None and (type(sequences) is not int or sequences < 1):
        refuse("give a number of concurrent sequences that is neither null nor a count of at least 1")
    template = options["chat_template_arguments"]
    if template is not None and (not isinstance(template, dict) or not template):
        refuse("give chat-template arguments that are neither null nor an object with arguments")
    return options


def read_options(path):
    """The loading options of an options file, checked."""
    with open(path, "rb") as handle:
        return checked_options(json.loads(handle.read()))


def checked_gpus(visible, options):
    """The GPUs a process may use, as CUDA_VISIBLE_DEVICES names them: refused unless they are exactly as many
    different GPUs as the options ask for, each of 1 to 7 (GPU 0 of this host is never ours)."""
    names = visible.split(",") if visible else []
    if len(names) != options["gpus"] or len(set(names)) != len(names) or any(name not in ALLOWED_GPUS for name in names):
        raise SystemExit("refused: CUDA_VISIBLE_DEVICES must name exactly the %d GPU(s) the options ask for, each of 1 to 7" % options["gpus"])
    return names


def engine_arguments(model_dir, options):
    """The arguments the engine is made with. With PLAIN_OPTIONS they are what the harness gave the engine before a
    judge had options (the grades and queries made so stay valid): tensor parallelism is named only for more than
    one GPU, and an option that is null is not named."""
    arguments = {"model": model_dir, "max_model_len": MAX_MODEL_TOKENS, "gpu_memory_utilization": options["gpu_memory_share"], "seed": 0}
    if options["gpus"] > 1:
        arguments["tensor_parallel_size"] = options["gpus"]
    for name, engine_name in _ENGINE_NAMES.items():
        if options[name] is not None:
            arguments[engine_name] = options[name]
    return arguments


def chat_arguments(options):
    """The arguments of the engine's chat call beside the conversations and the sampling."""
    arguments = {"use_tqdm": False}
    if options["chat_template_arguments"] is not None:
        arguments["chat_template_kwargs"] = options["chat_template_arguments"]
    return arguments


class LocalModel:
    def __init__(self, model_dir, options):
        self.options = checked_options(options)
        checked_gpus(os.environ.get("CUDA_VISIBLE_DEVICES", ""), self.options)
        import vllm
        self.vllm = vllm
        self.version = vllm.__version__
        self.engine = vllm.LLM(**engine_arguments(model_dir, self.options))

    def answers(self, prompts, sampling):
        """One answer per prompt, in order; each prompt is the one user message of a conversation. An answer that was
        cut by the token bound is returned as it is."""
        parameters = self.vllm.SamplingParams(**sampling)
        outputs = self.engine.chat([[{"role": "user", "content": prompt}] for prompt in prompts], sampling_params=parameters, **chat_arguments(self.options))
        return [output.outputs[0].text for output in outputs]
