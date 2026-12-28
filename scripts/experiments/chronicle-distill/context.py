"""Check chat-formatted input lengths, without loading any weights or contacting a provider."""

import argparse
import json
from pathlib import Path

from transformers import AutoTokenizer

from corpus import PROMPT, compact, examples, pilot, window


def tokens(tokenizer, system, payload):
    messages = [dict(role="system", content=system), dict(role="user", content=payload)]
    return tokenizer.apply_chat_template(messages, tokenize=True, return_dict=False, enable_thinking=False,
                                         add_generation_prompt=True)


def pressure():
    # Alternating letters and digits resist subword merging. Two prior fragments and long summaries.
    source, _ = window("|".join("t+" + "a0" * 950 for _ in range(64)))
    source["previous"] = dict(initialSummary="b1" * 500, updatedSummary="c2" * 500,
                              tags=[f"tag-{i}" for i in range(16)], omittedPrefixBytes=0,
                              sourceTail=[dict(messageId=f"p{i}", messagePosition=i, role="tool", text="d3" * 1024)
                                          for i in range(2)])
    for i, fragment in enumerate(source["fragments"], 2):
        fragment["messagePosition"] = i
    if len(compact({"fragments": source["fragments"]}).encode()) > 128 * 1024:
        raise ValueError("stress input exceeds source limit")
    return compact(source)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("directories", nargs="+", type=Path)
    args = parser.parse_args()
    inputs = list(examples(pilot()))
    for directory in args.directories:
        tokenizer = AutoTokenizer.from_pretrained(directory, local_files_only=True)
        tokenizer.backend_tokenizer.no_truncation()
        limit = json.loads((directory / "config.json").read_text())["text_config"]["max_position_embeddings"]
        lengths = [len(tokens(tokenizer, row["system"], row["payload"])) for row in inputs]
        worst = len(tokens(tokenizer, PROMPT, pressure()))
        print(compact(dict(model=directory.name, limit=limit, windows=len(lengths), pilotMax=max(lengths),
                           pressure=worst, remainingWith8192Reserved=limit - worst - 8192)))


if __name__ == "__main__":
    main()
