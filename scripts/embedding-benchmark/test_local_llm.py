"""Tests of a local model's loading options. Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import json
import os
import unittest

import local_llm

OPTIONS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "judge-options")
FIRST_JUDGE = "Qwen__Qwen3-30B-A3B-Instruct-2507"
MODEL = "/models/a-judge"


def options_of(name):
    return local_llm.read_options(os.path.join(OPTIONS, name + ".json"))


class FirstJudge(unittest.TestCase):
    """The first judge is loaded as it was before a judge had options: its grades stay valid."""

    def test_its_options_are_the_plain_ones(self):
        self.assertEqual(options_of(FIRST_JUDGE), local_llm.PLAIN_OPTIONS)

    def test_the_engine_gets_what_it_got_before_a_judge_had_options(self):
        # The call the harness made: vllm.LLM(model=model_dir, max_model_len=MAX_MODEL_TOKENS, gpu_memory_utilization=GPU_MEMORY_SHARE, seed=0)
        # with MAX_MODEL_TOKENS = 8192 and GPU_MEMORY_SHARE = 0.92, and engine.chat(conversations, sampling_params=parameters, use_tqdm=False).
        engine = local_llm.engine_arguments(MODEL, options_of(FIRST_JUDGE))
        self.assertEqual(json.dumps(engine), '{"model": "/models/a-judge", "max_model_len": 8192, "gpu_memory_utilization": 0.92, "seed": 0}')
        self.assertEqual(json.dumps(local_llm.chat_arguments(options_of(FIRST_JUDGE))), '{"use_tqdm": false}')


class Options(unittest.TestCase):
    def test_every_options_file_of_the_campaign_is_valid_and_named_by_a_model_directory(self):
        names = sorted(os.listdir(OPTIONS))
        self.assertEqual(names, ["Qwen__Qwen3-30B-A3B-Instruct-2507.json", "Qwen__Qwen3.8-27B.json", "mistralai__Mistral-Small-4-119B-2603.json"])
        for name in names:
            self.assertEqual(sorted(options_of(name[:-len(".json")])), sorted(local_llm.OPTION_KEYS))

    def test_a_stated_option_reaches_the_engine_and_a_null_one_is_not_named(self):
        options = dict(local_llm.PLAIN_OPTIONS, gpus=2, gpu_memory_share=0.8, tokenizer_mode="mistral", limit_mm_per_prompt={"image": 0},
                       max_concurrent_sequences=256, moe_backend="triton", chat_template_arguments={"reasoning_effort": "none"})
        self.assertEqual(local_llm.engine_arguments(MODEL, options), {
            "model": MODEL, "max_model_len": local_llm.MAX_MODEL_TOKENS, "gpu_memory_utilization": 0.8, "seed": 0, "tensor_parallel_size": 2,
            "tokenizer_mode": "mistral", "limit_mm_per_prompt": {"image": 0}, "max_num_seqs": 256, "moe_backend": "triton"})
        self.assertEqual(local_llm.chat_arguments(options), {"use_tqdm": False, "chat_template_kwargs": {"reasoning_effort": "none"}})

    def test_the_judging_protocol_is_no_option(self):
        for name in ("temperature", "max_tokens", "prompt", "max_model_len", "seed"):
            with self.assertRaises(SystemExit):
                local_llm.checked_options(dict(local_llm.PLAIN_OPTIONS, **{name: 1}))

    def test_options_are_refused_unless_every_key_is_there_with_a_value_of_its_kind(self):
        for key in local_llm.OPTION_KEYS:
            with self.assertRaises(SystemExit):
                local_llm.checked_options({name: value for name, value in local_llm.PLAIN_OPTIONS.items() if name != key})
        for change in ({"gpus": 0}, {"gpus": 8}, {"gpus": "2"}, {"gpus": True}, {"gpu_memory_share": 0.0}, {"gpu_memory_share": 1.5}, {"gpu_memory_share": 1},
                       {"tokenizer_mode": ""}, {"config_format": 1}, {"load_format": []}, {"limit_mm_per_prompt": {}}, {"limit_mm_per_prompt": {"image": -1}},
                       {"limit_mm_per_prompt": {"image": "0"}}, {"max_concurrent_sequences": 0}, {"max_concurrent_sequences": "256"}, {"moe_backend": ""}, {"moe_backend": 1}, {"chat_template_arguments": {}}, {"chat_template_arguments": "enable_thinking"}):
            with self.assertRaises(SystemExit, msg=change):
                local_llm.checked_options(dict(local_llm.PLAIN_OPTIONS, **change))
        with self.assertRaises(SystemExit):
            local_llm.checked_options([])


class Gpus(unittest.TestCase):
    def test_the_visible_gpus_are_exactly_those_the_options_ask_for(self):
        one, two = local_llm.PLAIN_OPTIONS, dict(local_llm.PLAIN_OPTIONS, gpus=2)
        self.assertEqual(local_llm.checked_gpus("2", one), ["2"])
        self.assertEqual(local_llm.checked_gpus("7,3", two), ["7", "3"])
        for visible, options in (("", one), ("2,3", one), ("2", two), ("2,3,4", two), ("3,3", two)):
            with self.assertRaises(SystemExit, msg=visible):
                local_llm.checked_gpus(visible, options)

    def test_gpu_0_and_what_is_not_a_gpu_of_1_to_7_are_never_taken(self):
        one, two = local_llm.PLAIN_OPTIONS, dict(local_llm.PLAIN_OPTIONS, gpus=2)
        for visible, options in (("0", one), ("8", one), ("10", one), ("GPU-2", one), (" 2", one), ("0,1", two), ("1,0", two), ("1,", two), ("1, 2", two)):
            with self.assertRaises(SystemExit, msg=visible):
                local_llm.checked_gpus(visible, options)

    def test_a_model_is_not_made_on_other_gpus_than_its_options_ask_for(self):
        before = os.environ.get("CUDA_VISIBLE_DEVICES")
        try:
            for visible in ("0", "1,2", ""):
                os.environ["CUDA_VISIBLE_DEVICES"] = visible
                with self.assertRaises(SystemExit):
                    local_llm.LocalModel(MODEL, local_llm.PLAIN_OPTIONS)
        finally:
            if before is None:
                del os.environ["CUDA_VISIBLE_DEVICES"]
            else:
                os.environ["CUDA_VISIBLE_DEVICES"] = before


if __name__ == "__main__":
    unittest.main()
