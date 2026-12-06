#!/usr/bin/env python3
"""The ids of an index profile and of its embedding space, under model identity v1 and under model identity v2.

For the count before a change of the embedding space (docs/operations.md, "A change of the embedding model"): the v1
profile id that this prints is a CANDIDATE of `chronicle-server count-embedding-change`. A run of a release before
model identity v2 stored its window decisions under that id; the server no longer computes it.

The members are those of today's registry rows of the owners' target and of its embedding space (ch_index_profiles,
ch_embedding_spaces), and for each of the two endpoints of the configuration of that time its address or the hash of
its address. The script reads no database and no file, and prints four lines:

    v1-space <id>
    v1-profile <id>
    v2-space <id>
    v2-profile <id>

The v2 ids are the ids of the owners' target and of its space in today's registry: another id there means that a
member was mistyped.

    endpoint(a) = SHA-256, in lower-case hexadecimal, of the UTF-8 bytes of the address a (no quotes, no escapes)
    id(x)       = that digest of the UTF-8 bytes of the compact JSON text of the array x
    v1 space    = id(["embedding-space-v1", endpoint(embedding endpoint), model, revision, dimensions, sendDimensions,
                      queryPrefix, documentPrefix, "cosine"])
    v1 profile  = id(["context-aware-problems-profile-v1", v1 space, ["index-profile-descriptor-v1",
                      [endpoint(annotation endpoint), model, revision, request policy, response bound], passage identity]])
    v2 space    = id(["embedding-space-v2", model, revision, dimensions, sendDimensions, queryPrefix, documentPrefix,
                      "cosine"])
    v2 profile  = id(["context-aware-problems-profile-v2", v2 space, ["index-profile-descriptor-v2",
                      [model, revision, request policy, response bound], passage identity]])

Refused, with status 2 and nothing printed on standard output: a member with a quote, a backslash or a character
outside U+0020 to U+007E (the JSON text of any other member is the member between two quotes); an address that is
empty or has a character outside U+0021 to U+007E (an address is digested as its bytes, so a stray space or line end
would change the ids unseen: give the hash instead); dimensions that are no integer; a sendDimensions that is neither
`true` nor `false`; a hash that is not 64 lower-case hexadecimal digits; an option that the script does not have, one
without a value, one given twice, a missing member, and an argument that is no option.

A refusal is one line on standard error, `embedding-profile-ids: refused: ...`. It names the option that it refuses
and never an option's value: an address that the script is given is in no line that it writes, however its option
was mistyped. So the script reads its arguments itself, and of an option that it does not have it writes the name's
own characters alone.
"""
import hashlib
import re
import sys

MEMBERS = ("embedding-model", "embedding-revision", "dimensions", "send-dimensions", "query-prefix", "document-prefix",
           "annotation-model", "annotation-revision", "request-policy", "response-bound", "passage-identity")
ENDPOINTS = ("embedding-endpoint", "embedding-endpoint-hash", "annotation-endpoint", "annotation-endpoint-hash")
USAGE = "usage: embedding-profile-ids.py " + " ".join(f"--{name}=VALUE" for name in MEMBERS) + " " + " ".join(
    f"(--{name}=ADDRESS | --{name}-hash=HASH)" for name in ("embedding-endpoint", "annotation-endpoint"))


class Refused(Exception):
    pass


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def text(name: str, value: str) -> str:
    """The JSON text of a string member: the member between two quotes, which holds for the characters admitted."""
    for character in value:
        if character in '"\\' or not (0x20 <= ord(character) <= 0x7E):
            raise Refused(f"{name}: a quote, a backslash or a character outside U+0020 to U+007E")
    return '"' + value + '"'


def integer(name: str, value: str) -> str:
    if not re.fullmatch(r"0|[1-9][0-9]*", value):
        raise Refused(f"{name}: not an integer")
    return value


def boolean(name: str, value: str) -> str:
    if value not in ("true", "false"):
        raise Refused(f"{name}: neither true nor false")
    return value


def endpoint(name: str, address, given) -> str:
    """The hash of an endpoint's address: of the address as its bytes, or the hash as it was given."""
    if (address is None) == (given is None):
        raise Refused(f"{name}: give the address or its hash, one of the two")
    if given is not None:
        if not re.fullmatch(r"[0-9a-f]{64}", given):
            raise Refused(f"{name} hash: not 64 lower-case hexadecimal digits")
        return given
    if address == "" or any(not (0x21 <= ord(character) <= 0x7E) for character in address):
        raise Refused(f"{name}: an address that is empty or has a character outside U+0021 to U+007E")
    return digest(address.encode("utf-8"))


def options(arguments) -> dict:
    """The options that `arguments` give, by name: each is --NAME=VALUE, or --NAME and VALUE as the next argument.
    What is refused is named by an option's name or by an argument's place, never by anything that can be a value:
    of an option that the script does not have, the lower-case letters and hyphens that its name begins with."""
    given = {}
    place = 0
    while place < len(arguments):
        argument = arguments[place]
        if not argument.startswith("--"):
            raise Refused(f"argument {place + 1}: no option (--NAME=VALUE)")
        name, separator, value = argument[2:].partition("=")
        if name not in MEMBERS + ENDPOINTS:
            written = re.match(r"[a-z-]*", name).group(0)
            raise Refused(f"--{written}: no option of this script" + ("" if written == name else " is written so (--NAME=VALUE)"))
        if not separator:
            place += 1
            if place == len(arguments) or arguments[place].startswith("--"):
                raise Refused(f"--{name}: no value")
            value = arguments[place]
        if name in given:
            raise Refused(f"--{name}: given twice")
        given[name] = value
        place += 1
    missing = [name for name in MEMBERS if name not in given]
    if missing:
        raise Refused("missing: " + ", ".join("--" + name for name in missing))
    return given


def array(*members: str) -> str:
    """The compact JSON text of an array of members that are JSON texts already."""
    return "[" + ",".join(members) + "]"


def identifier(compact: str) -> str:
    return digest(compact.encode("utf-8"))


def main(arguments) -> int:
    if arguments in (["--help"], ["-h"]):
        print(USAGE)
        return 0
    try:
        given = options(arguments)
        space = [text("embedding-model", given["embedding-model"]), text("embedding-revision", given["embedding-revision"]),
                 integer("dimensions", given["dimensions"]), boolean("send-dimensions", given["send-dimensions"]),
                 text("query-prefix", given["query-prefix"]), text("document-prefix", given["document-prefix"]), '"cosine"']
        annotation = [text("annotation-model", given["annotation-model"]), text("annotation-revision", given["annotation-revision"]),
                      text("request-policy", given["request-policy"]), text("response-bound", given["response-bound"])]
        passages = text("passage-identity", given["passage-identity"])
        embedding_endpoint = endpoint("embedding-endpoint", given.get("embedding-endpoint"), given.get("embedding-endpoint-hash"))
        annotation_endpoint = endpoint("annotation-endpoint", given.get("annotation-endpoint"), given.get("annotation-endpoint-hash"))
    except Refused as refused:
        print(f"embedding-profile-ids: refused: {refused}", file=sys.stderr)
        return 2
    quoted = lambda value: '"' + value + '"'
    v1_space = identifier(array('"embedding-space-v1"', quoted(embedding_endpoint), *space))
    v1_profile = identifier(array('"context-aware-problems-profile-v1"', quoted(v1_space),
                                  array('"index-profile-descriptor-v1"', array(quoted(annotation_endpoint), *annotation), passages)))
    v2_space = identifier(array('"embedding-space-v2"', *space))
    v2_profile = identifier(array('"context-aware-problems-profile-v2"', quoted(v2_space),
                                  array('"index-profile-descriptor-v2"', array(*annotation), passages)))
    print(f"v1-space {v1_space}\nv1-profile {v1_profile}\nv2-space {v2_space}\nv2-profile {v2_profile}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
