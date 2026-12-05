"""Tests of the student unit's pure rules. Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import hashlib
import unittest

import benchmark_eval
import student_data as data

CUT = 1000


def line(path, session_id, kind="subagent", family_directory="r1", last_ms=500, size=10, mtime_ns=7, parent_session=None, changed=False):
    return {"path": path, "size": size, "mtime_ns": mtime_ns, "kind": kind, "family_directory": family_directory if kind == "subagent" else None,
            "session_id": session_id, "parent_session": parent_session, "last_ms": last_ms, "changed_while_read": changed}


def session(files=(("f", 10, 7),), last_ms=500, untimed_files=0, changed_files=0, roots=("r1",), parents=()):
    return {"files": [list(file) for file in files], "roots": list(roots), "last_ms": last_ms, "untimed_files": untimed_files,
            "changed_files": changed_files, "parents": list(parents)}


class ScannedSessions(unittest.TestCase):
    def test_a_session_merges_its_files_and_takes_the_latest_time(self):
        sessions = data.scanned_sessions([line("b", "s1", last_ms=700), line("a", "s1", family_directory="r2", last_ms=300), line("c", None)])
        self.assertEqual(sessions, {"s1": {"files": [["a", 10, 7], ["b", 10, 7]], "roots": ["r1", "r2"], "last_ms": 700, "untimed_files": 0,
                                           "changed_files": 0, "parents": []}})

    def test_a_main_session_is_its_own_root(self):
        self.assertEqual(data.scanned_sessions([line("a", "m1", kind="main")])["m1"]["roots"], ["m1"])

    def test_a_file_without_time_or_changed_while_read_is_counted(self):
        sessions = data.scanned_sessions([line("a", "s1", last_ms=None), line("b", "s1", changed=True)])
        self.assertEqual((sessions["s1"]["untimed_files"], sessions["s1"]["changed_files"], sessions["s1"]["last_ms"]), (1, 1, 500))
        self.assertIsNone(data.scanned_sessions([line("a", "s1", last_ms=None)])["s1"]["last_ms"])

    def test_a_parent_is_named_by_the_path_of_a_scanned_file_only(self):
        sessions = data.scanned_sessions([line("p.jsonl", "m1", kind="main"), line("c.jsonl", "m2", kind="main", parent_session="p.jsonl"),
                                          line("d.jsonl", "m3", kind="main", parent_session="gone.jsonl"), line("e.jsonl", "m1", kind="main", parent_session="p.jsonl")])
        self.assertEqual((sessions["m2"]["parents"], sessions["m3"]["parents"], sessions["m1"]["parents"]), (["m1"], [], []))


class Families(unittest.TestCase):
    def test_sessions_of_one_root_are_one_family_and_others_are_not(self):
        sessions = data.scanned_sessions([line("a", "s1"), line("b", "s2"), line("c", "s3", family_directory="r2"), line("d", "r1", kind="main")])
        self.assertEqual(data.family_components(sessions), {"s1": "r1", "s2": "r1", "s3": "r2", "r1": "r1"})

    def test_a_session_of_two_roots_joins_them_and_everything_under_them(self):
        sessions = data.scanned_sessions([line("a", "s1", family_directory="r2"), line("b", "s1", family_directory="r3"), line("c", "s2", family_directory="r3"),
                                          line("d", "s3", family_directory="r2"), line("e", "s4", family_directory="r1"),
                                          line("f", "s5", family_directory="r4"), line("g", "s5", family_directory="r3")])
        families = data.family_components(sessions)
        self.assertEqual({families[name] for name in ("s1", "s2", "s3", "s5")}, {"r2"})
        self.assertEqual(families["s4"], "r1")

    def test_a_session_is_of_the_family_of_the_session_it_names_as_parent(self):
        sessions = data.scanned_sessions([line("p", "m9", kind="main"), line("c", "m5", kind="main", parent_session="p"), line("s", "s1", family_directory="m5"),
                                          line("o", "m7", kind="main")])
        self.assertEqual(data.family_components(sessions), {"m9": "m5", "m5": "m5", "s1": "m5", "m7": "m7"})


class Rules(unittest.TestCase):
    def reason(self, **changes):
        arguments = {"session_format": "Pi", "producer": "p", "session": session(), "sampled_producers": set(), "asking_producers": set(), "cut_ms": CUT}
        arguments.update(changes)
        return data.exclusion(**arguments)

    def test_a_session_before_the_cut_that_nothing_excludes_passes(self):
        self.assertIsNone(self.reason())

    def test_each_rule_excludes_and_the_first_in_order_is_the_reason(self):
        self.assertEqual(self.reason(sampled_producers={"p"}, asking_producers={"p"}, session=None), data.SAMPLED_PRODUCER)
        self.assertEqual(self.reason(session=None, asking_producers={"p"}), data.NO_TRANSCRIPT)
        self.assertEqual(self.reason(session_format="Historian"), data.NO_TRANSCRIPT)
        self.assertEqual(self.reason(asking_producers={"p"}, session=session(last_ms=CUT)), data.ASKED)
        self.assertEqual(self.reason(session=session(last_ms=None)), data.UNTIMED)
        self.assertEqual(self.reason(session=session(untimed_files=1)), data.UNTIMED)
        self.assertEqual(self.reason(session=session(changed_files=1)), data.CHANGED_WHILE_READ)

    def test_the_cut_itself_is_not_before_the_cut(self):
        self.assertEqual(self.reason(session=session(last_ms=CUT)), data.NOT_BEFORE_CUT)
        self.assertIsNone(self.reason(session=session(last_ms=CUT - 1)))

    def test_the_plans_cut_is_the_instant_it_names(self):
        self.assertEqual(data.CUT_MS, 1796161359359)


class Reserve(unittest.TestCase):
    def test_the_order_is_by_corpus_sessions_then_by_name_and_every_third_from_the_second_is_reserved(self):
        counts = {"e": 1, "a": 5, "c": 2, "b": 5, "d": 2, "f": 1, "g": 1}
        self.assertEqual(data.reserve_order(counts), ["a", "b", "c", "d", "e", "f", "g"])
        self.assertEqual(data.reserved(counts, 3, 1), {"b", "e"})
        self.assertEqual(data.reserved(counts, 3, 0), {"a", "d", "g"})

    def test_the_three_residues_part_the_families(self):
        counts = {str(number): number % 4 for number in range(20)}
        parts = [data.reserved(counts, 3, residue) for residue in range(3)]
        self.assertEqual(set().union(*parts), set(counts))
        self.assertEqual(sum(len(part) for part in parts), len(counts))

    def test_the_plans_reserve_is_every_third_from_the_second(self):
        self.assertEqual((data.RESERVE_MODULUS, data.RESERVE_RESIDUE), (3, 1))


class OneSessionAProducer(unittest.TestCase):
    def test_the_session_with_the_most_pieces_is_read_and_of_equal_ones_the_smaller_id(self):
        self.assertEqual(data.one_session_a_producer([("s2", "p", 5), ("s1", "p", 5), ("s3", "p", 4), ("s4", "q", 0), ("s5", "q", None)]), {"p": "s1", "q": "s4"})
        self.assertEqual(data.one_session_a_producer([("s1", "p", 5), ("s2", "p", 9)]), {"p": "s2"})

    def test_a_producer_id_without_an_indexed_session_has_none(self):
        self.assertEqual(data.one_session_a_producer([("s1", "p", None)]), {})


class TwoScans(unittest.TestCase):
    def test_a_session_that_is_the_same_in_both_scans_and_before_the_cut_is_kept(self):
        self.assertIsNone(data.unstable(session(), session(), CUT))

    def test_what_is_not_the_same_or_not_known_is_left_out(self):
        self.assertEqual(data.unstable(None, session(), CUT), data.MISSING_FROM_A_SCAN)
        self.assertEqual(data.unstable(session(), None, CUT), data.MISSING_FROM_A_SCAN)
        self.assertEqual(data.unstable(session(), session(files=(("f", 11, 7),)), CUT), data.FILES_DIFFER)
        self.assertEqual(data.unstable(session(), session(files=(("f", 10, 8),)), CUT), data.FILES_DIFFER)
        self.assertEqual(data.unstable(session(), session(files=(("f", 10, 7), ("g", 1, 1))), CUT), data.FILES_DIFFER)
        self.assertEqual(data.unstable(session(untimed_files=1), session(untimed_files=1), CUT), data.UNTIMED)
        self.assertEqual(data.unstable(session(), session(changed_files=1), CUT), data.CHANGED_WHILE_READ)
        self.assertEqual(data.unstable(session(changed_files=1), session(), CUT), data.CHANGED_WHILE_READ)
        self.assertEqual(data.unstable(session(last_ms=400), session(last_ms=500), CUT), data.LAST_DIFFERS)
        self.assertEqual(data.unstable(session(last_ms=CUT), session(last_ms=CUT), CUT), data.NOT_BEFORE_CUT)


class Pieces(unittest.TestCase):
    def test_times_of_a_record_merge_to_the_latest_and_to_none_when_one_is_unknown(self):
        self.assertEqual(data.merged_record_times([{"a": 1, "b": 5, "c": None}, {"a": 3, "b": 2, "c": 4, "d": 9}, {"d": None}]), {"a": 3, "b": 5, "c": None, "d": None})

    def test_a_piece_is_kept_only_when_every_span_is_of_a_record_before_the_cut(self):
        times = {"a": 10, "b": CUT, "c": None}
        self.assertEqual(data.piece_verdict(["a"], times, CUT), data.PIECE_KEPT)
        self.assertEqual(data.piece_verdict(["a", "a"], times, CUT), data.PIECE_KEPT)
        self.assertEqual(data.piece_verdict(["a", "x"], times, CUT), data.PIECE_UNMATCHED)
        self.assertEqual(data.piece_verdict([], times, CUT), data.PIECE_UNMATCHED)
        self.assertEqual(data.piece_verdict(["a", "c"], times, CUT), data.PIECE_UNTIMED)
        self.assertEqual(data.piece_verdict(["a", "b"], times, CUT), data.PIECE_NOT_BEFORE_CUT)


class Passages(unittest.TestCase):
    def test_texts_are_compared_without_their_trailing_white_space(self):
        self.assertEqual(data.text_key("a b \n\t"), data.text_key("a b"))
        self.assertNotEqual(data.text_key(" a b"), data.text_key("a b"))
        self.assertNotEqual(data.text_key("a  b"), data.text_key("a b"))

    def test_a_piece_is_classed_by_the_first_rule_that_takes_it(self):
        corpus, earlier, placeholders = {data.text_key("in the corpus")}, {data.text_key("seen")}, ("<|image|>",)

        def of(text):
            return data.piece_class(text, data.text_key(text), corpus, earlier, placeholders)

        self.assertEqual(of(" \n\t"), data.EMPTY)
        self.assertEqual(of("in the corpus\n"), data.EQUAL_TO_CORPUS)
        self.assertEqual(of("seen  "), data.REPEAT)
        self.assertEqual(of("a picture <|image|> here"), data.PLACEHOLDER)
        self.assertEqual(of("new text\n"), data.PASSAGE)
        self.assertEqual(data.piece_class("in the corpus", data.text_key("in the corpus"), corpus, corpus, placeholders), data.EQUAL_TO_CORPUS)

    def test_a_passage_s_group_is_its_family_and_a_text_of_several_families_is_its_own(self):
        key = data.text_key("t")
        self.assertEqual(data.group_of(["r1"], key), "family:r1")
        self.assertEqual(data.group_of(["r1", "r2"], key), "text:" + key.hex())
        self.assertNotEqual(data.group_of(["r1", "r2"], key), data.group_of(["r1", "r2"], data.text_key("u")))

    def test_the_plan_s_constants(self):
        self.assertEqual((data.DOCUMENT_TOKEN_LIMIT, data.SOURCE_MIN_BYTES, data.SOURCES_PER_SESSION, data.HELD_OUT_QUERIES), (2048, 400, 200, 2000))
        self.assertEqual((data.COMMON_STRING_SAMPLE, data.COMMON_STRING_MAX, data.KINDS), (20000, 3, ("question", "keywords", "string", "instruction")))


class Sources(unittest.TestCase):
    def test_a_source_has_400_bytes_and_one_family(self):
        self.assertTrue(data.may_be_source("x" * 400, ["r1"]))
        self.assertFalse(data.may_be_source("x" * 399, ["r1"]))
        self.assertTrue(data.may_be_source("\u00e9" * 200, ["r1"]))
        self.assertFalse(data.may_be_source("x" * 400, ["r1", "r2"]))

    def test_a_session_gives_all_its_sources_up_to_the_cap_and_a_seeded_draw_beyond(self):
        self.assertEqual(data.draw_sources("s", [5, 1, 3], 7, 3), [1, 3, 5])
        drawn = data.draw_sources("s", range(1000), 7, 200)
        self.assertEqual((len(drawn), len(set(drawn)), drawn), (200, 200, sorted(drawn)))
        self.assertEqual(drawn, data.draw_sources("s", reversed(range(1000)), 7, 200))
        self.assertNotEqual(drawn, data.draw_sources("t", range(1000), 7, 200))
        self.assertNotEqual(drawn, data.draw_sources("s", range(1000), 8, 200))

    def test_the_kinds_have_equal_chances_and_a_source_always_the_same(self):
        kinds = [data.kind_of("s", piece, 7) for piece in range(4000)]
        self.assertEqual(kinds, [data.kind_of("s", piece, 7) for piece in range(4000)])
        for kind in data.KINDS:
            self.assertTrue(900 < kinds.count(kind) < 1100)
        self.assertNotEqual(kinds, [data.kind_of("t", piece, 7) for piece in range(4000)])

    def test_the_prompts_are_the_plan_s(self):
        self.assertEqual({kind: benchmark_eval.prompt_id(prompt) for kind, prompt in data.PROMPTS.items()}, data.PROMPT_IDS)
        self.assertNotIn(benchmark_eval.prompt_id(benchmark_eval.WRITER_PROMPT), data.PROMPT_IDS.values())
        for prompt in data.PROMPTS.values():
            self.assertEqual(prompt.count("{passage}"), 1)


class Filters(unittest.TestCase):
    PASSAGE = "The worker renews its lease every thirty seconds; error E4012 lease_expired in worker/renew.py was fixed."

    def test_a_string_is_copied_from_the_passage_or_dropped(self):
        self.assertEqual(data.query_verdict("string", "E4012 lease_expired\n", self.PASSAGE), ("E4012 lease_expired", data.KEPT))
        self.assertEqual(data.query_verdict("string", "\n worker/renew.py \nmore", self.PASSAGE), ("worker/renew.py", data.KEPT))
        self.assertEqual(data.query_verdict("string", "NONE", self.PASSAGE), (None, data.NO_STRING_REASON))
        self.assertEqual(data.query_verdict("string", "e4012 lease_expired", self.PASSAGE), (None, "not in the passage"))
        self.assertEqual(data.query_verdict("string", "E40", self.PASSAGE), (None, "length"))
        self.assertEqual(data.query_verdict("string", "x" * 81, "x" * 100), (None, "length"))
        self.assertEqual(data.query_verdict("string", " \n", self.PASSAGE), (None, "empty"))

    def test_a_question_has_its_words_its_mark_and_its_own_wording(self):
        self.assertEqual(data.query_verdict("question", '"How often does a worker renew what it holds?"', self.PASSAGE),
                         ("How often does a worker renew what it holds?", data.KEPT))
        self.assertEqual(data.query_verdict("question", "How often does a worker renew what it holds", self.PASSAGE)[1], "form")
        self.assertEqual(data.query_verdict("question", "How often?", self.PASSAGE)[1], "length")
        self.assertEqual(data.query_verdict("question", "Why is it that the worker renews its lease every day?", self.PASSAGE)[1], "copied")
        self.assertEqual(data.query_verdict("question", "", self.PASSAGE)[1], "empty")

    def test_keywords_are_one_to_six_words(self):
        self.assertEqual(data.query_verdict("keywords", "lease renewal worker fault", self.PASSAGE), ("lease renewal worker fault", data.KEPT))
        self.assertEqual(data.query_verdict("keywords", "one two three four five six seven", self.PASSAGE)[1], "length")

    def test_an_instruction_begins_with_the_fixed_words(self):
        good = "Find the session in which a lease renewal fault of some worker got repaired."
        self.assertEqual(data.query_verdict("instruction", good, self.PASSAGE), (good, data.KEPT))
        self.assertEqual(data.query_verdict("instruction", "Locate the session in which a lease renewal fault of some worker got repaired.", self.PASSAGE)[1], "form")
        self.assertEqual(data.query_verdict("instruction", "Find the session in which it broke.", self.PASSAGE)[1], "length")

    def test_the_folded_form_is_the_harness_s(self):
        self.assertEqual(data.folded("  Copper\tBRIDGE \n stra\u00dfe "), "copper bridge strasse")
        for passage, query in (("The Copper  Bridge fell", "copper bridge"), ("copper\nbridge", "Copper Bridge"), ("copperbridge", "copper bridge")):
            self.assertEqual(benchmark_eval.holds_folded(passage, query), data.folded(query) in data.folded(passage))

    def test_a_string_in_more_than_three_passages_of_other_families_is_too_common(self):
        sample = [("r1", "has abc"), ("r2", "abc too"), ("r3", "abc"), ("r4", "no"), ("r5", "xabcx")]
        self.assertTrue(data.too_common("abc", sample, "r9", 3))
        self.assertFalse(data.too_common("abc", sample, "r2", 3))
        self.assertFalse(data.too_common("abc", sample[:4], "r9", 3))
        self.assertFalse(data.too_common("ABC", sample, "r9", 3))


class Table(unittest.TestCase):
    def test_the_builder_s_order_is_by_the_hash_of_the_id_and_its_first_queries_are_held_out(self):
        ids = [data.query_id("string", "s", piece, "q%d" % piece) for piece in range(50)]
        order = data.builder_order(ids)
        self.assertEqual(sorted(order), sorted(ids))
        self.assertEqual(order, sorted(ids, key=lambda query: hashlib.sha256(query.encode()).hexdigest()))
        self.assertEqual(data.builder_held_out(ids, 5), set(order[:5]))
        self.assertEqual(data.builder_held_out(reversed(ids), 5), set(order[:5]))
        self.assertEqual(len(set(ids)), 50)
        self.assertNotEqual(data.query_id("string", "s", 1, "q"), data.query_id("keywords", "s", 1, "q"))

    def test_a_passage_is_carried_by_a_training_query_of_its_own_family_in_turns(self):
        families = [["a"], ["a"], ["a"], ["a"], ["a"], ["b"], ["b"], ["a", "b"], ["c"], ["c", "d"], ["a"]]
        source_of = {"q1": 0, "q2": 1, "held": 10, "q3": 5}
        carried, nothing = data.attachments(families, source_of, {"held"})
        self.assertEqual(carried, {"q1": [2, 4], "q2": [3, 7], "q3": [6]})
        self.assertEqual(nothing, [8, 9])

    def test_a_source_is_carried_by_no_other_query_and_a_held_out_query_carries_nothing(self):
        families = [["a"], ["a"], ["a"]]
        carried, nothing = data.attachments(families, {"t": 0, "held": 1}, {"held"})
        self.assertEqual((carried, nothing), ({"t": [2]}, []))
        carried, nothing = data.attachments(families, {"held": 1}, {"held"})
        self.assertEqual((carried, nothing), ({}, [0, 2]))

    def test_a_text_of_several_families_goes_to_the_first_of_them_that_has_a_training_query(self):
        carried, nothing = data.attachments([["b"], ["a", "b"], ["a", "c"]], {"q": 0}, set())
        self.assertEqual((carried, nothing), ({"q": [1]}, [2]))


if __name__ == "__main__":
    unittest.main()
