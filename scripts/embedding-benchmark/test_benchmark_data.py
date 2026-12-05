"""Tests of the dataset's pure rules. Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import unittest

import benchmark_data as data


def call(service, query, asked_at_ms, asked_in, mode="lexical"):
    return {"service": service, "query": query, "mode": mode, "asked_at_ms": asked_at_ms, "asked_in": asked_in, "other_arguments": {"limit": asked_at_ms}}


def assistant(blocks, timestamp="2026-11-02T10:00:00.000Z"):
    return {"type": "message", "timestamp": timestamp, "message": {"role": "assistant", "content": blocks, "timestamp": 5}}


def tool_call(name, arguments):
    return {"type": "toolCall", "id": "c1", "name": name, "arguments": arguments}


class Instants(unittest.TestCase):
    def test_an_instant_is_milliseconds_since_the_epoch_whatever_its_offset(self):
        self.assertEqual(data.instant_ms("1970-01-01T00:00:01.500Z"), 1500)
        self.assertEqual(data.instant_ms("2026-12-05T01:00:00+01:00"), data.instant_ms("2026-12-05T00:00:00Z"))
        self.assertEqual(data.instant_ms("2026-12-05T00:00:00.123456Z") - data.instant_ms("2026-12-05T00:00:00Z"), 123)

    def test_an_instant_without_offset_or_form_is_refused(self):
        for text in ("2026-12-05T00:00:00", "yesterday", "", None, 5):
            with self.assertRaises(data.Malformed):
                data.instant_ms(text)

    def test_the_month_is_the_utc_month(self):
        self.assertEqual(data.month_of(data.instant_ms("2026-12-01T00:30:00+01:00")), "2026-11")
        self.assertEqual(data.month_of(data.instant_ms("2026-12-01T00:00:00Z")), "2026-12")


class SearchCalls(unittest.TestCase):
    def test_a_call_carries_service_text_mode_time_and_its_other_arguments(self):
        record = assistant([{"type": "text", "text": "looking"},
                            tool_call("mcp__chronicle__search_sessions", {"query": " Copper  bridge ", "mode": "hybrid", "project": "p", "limit": 5}),
                            tool_call("mcp__haystack__retrieve", {"query": "q2"})])
        self.assertEqual(data.search_calls(record), [
            {"service": "chronicle", "query": " Copper  bridge ", "mode": "hybrid", "asked_at_ms": data.instant_ms("2026-11-02T10:00:00Z"), "other_arguments": {"limit": 5, "project": "p"}},
            {"service": "haystack", "query": "q2", "mode": "not-given", "asked_at_ms": data.instant_ms("2026-11-02T10:00:00Z"), "other_arguments": {}}])

    def test_the_time_is_the_records_and_else_the_messages(self):
        blocks = [tool_call("mcp__haystack__retrieve", {"query": "q"})]
        without = assistant(blocks)
        del without["timestamp"]
        self.assertEqual(data.search_calls(without)[0]["asked_at_ms"], 5)
        unusable = assistant(blocks, "2026-11-02T10:00:00")
        self.assertEqual(data.search_calls(unusable)[0]["asked_at_ms"], 5)
        neither = assistant(blocks)
        del neither["timestamp"], neither["message"]["timestamp"]
        self.assertIsNone(data.search_calls(neither)[0]["asked_at_ms"])

    def test_what_only_mentions_a_tool_is_not_a_call(self):
        named = tool_call("mcp__chronicle__search_sessions", {"query": "q"})
        not_calls = [
            assistant([tool_call("mcp__haystack__search", {"query": "q"})]),
            assistant([tool_call("mcp__chronicle__get_chunks", {"sessionId": "s"})]),
            assistant([tool_call("mcp__chronicle__search_sessions", {"query": ""})]),
            assistant([tool_call("mcp__chronicle__search_sessions", {"mode": "lexical"})]),
            assistant([tool_call("mcp__chronicle__search_sessions", {"query": 7})]),
            assistant([dict(named, type="text")]),
            assistant([{"type": "text", "text": '{"type":"toolCall","name":"mcp__chronicle__search_sessions","arguments":{"query":"q"}}'}]),
            {"type": "message", "timestamp": "2026-11-02T10:00:00Z", "message": {"role": "toolResult", "toolName": "mcp__chronicle__search_sessions", "content": [named]}},
            {"type": "message", "timestamp": "2026-11-02T10:00:00Z", "message": {"role": "user", "content": [named]}},
            {"type": "custom", "timestamp": "2026-11-02T10:00:00Z", "message": {"role": "assistant", "content": [named]}},
            {"type": "message", "message": {"role": "assistant", "content": "mcp__chronicle__search_sessions"}},
            {"type": "message", "message": None}, [], None, "mcp__chronicle__search_sessions",
        ]
        for record in not_calls:
            self.assertEqual(data.search_calls(record), [], record)

    def test_the_session_id_is_the_headers(self):
        self.assertEqual(data.session_header_id({"type": "session", "version": 3, "id": "abc"}), "abc")
        for record in ({"type": "message", "id": "abc"}, {"type": "session"}, {"type": "session", "id": ""}, {"type": "session", "id": 3}, []):
            self.assertIsNone(data.session_header_id(record))


class DistinctQueries(unittest.TestCase):
    def test_an_exact_duplicate_counts_once_and_keeps_the_earliest_call(self):
        calls = [call("chronicle", "copper bridge", 300, "s3", "semantic"), call("chronicle", "copper bridge", 100, "s1", "lexical"),
                 call("chronicle", "copper bridge", 200, "s2", "hybrid")]
        for order in (calls, calls[::-1], calls[1:] + calls[:1]):
            queries = data.distinct_queries(order)
            self.assertEqual(len(queries), 1)
            self.assertEqual((queries[0]["asked_at_ms"], queries[0]["asked_in"], queries[0]["mode"], queries[0]["other_arguments"]), (100, "s1", "lexical", {"limit": 100}))
            self.assertEqual((queries[0]["calls"], queries[0]["modes"]), (3, ["hybrid", "lexical", "semantic"]))

    def test_only_exact_texts_are_duplicates(self):
        texts = ["copper bridge", "Copper bridge", "copper bridge ", "copper  bridge", "copper\u00a0bridge"]
        queries = data.distinct_queries([call("chronicle", text, 100 + index, "s") for index, text in enumerate(texts)])
        self.assertEqual(sorted(query["query"] for query in queries), sorted(texts))
        self.assertEqual(len({query["id"] for query in queries}), len(texts))

    def test_the_same_text_asked_of_two_services_is_two_queries(self):
        queries = data.distinct_queries([call("chronicle", "q", 100, "s"), call("haystack", "q", 50, "s")])
        self.assertEqual([(query["service"], query["asked_at_ms"]) for query in queries], [("chronicle", 100), ("haystack", 50)])
        self.assertNotEqual(queries[0]["id"], queries[1]["id"])

    def test_calls_of_equal_time_resolve_by_session_whatever_the_order_read(self):
        calls = [call("haystack", "q", 100, "s2", "semantic"), call("haystack", "q", 100, "s1", "lexical")]
        for order in (calls, calls[::-1]):
            self.assertEqual(data.distinct_queries(order)[0]["asked_in"], "s1")

    def test_a_text_with_half_a_surrogate_pair_has_an_id(self):
        self.assertEqual(len(data.query_id("chronicle", "broken \ud83d text")), 24)


class Split(unittest.TestCase):
    def queries(self, times):
        return data.distinct_queries([call("chronicle", "q%d" % index, moment, "s") for index, moment in enumerate(times)])

    def test_the_newest_thirty_percent_are_held_out(self):
        queries = self.queries(range(1000, 1010))
        split = data.split_by_time(queries)
        self.assertEqual([split[query["id"]] for query in queries], [data.TUNING] * 7 + [data.HELD_OUT] * 3)

    def test_every_held_out_query_is_at_least_as_new_as_every_tuning_query(self):
        queries = self.queries([5, 3, 9, 1, 7, 7, 7, 2, 8, 4, 6])
        split = data.split_by_time(queries)
        tuning = [query["asked_at_ms"] for query in queries if split[query["id"]] == data.TUNING]
        held_out = [query["asked_at_ms"] for query in queries if split[query["id"]] == data.HELD_OUT]
        self.assertEqual(len(held_out), 4)
        self.assertLessEqual(max(tuning), min(held_out))

    def test_the_held_out_count_rounds_up(self):
        self.assertEqual([data.held_out_count(total) for total in (0, 1, 2, 3, 4, 10, 11, 54, 78, 100, 244)], [0, 1, 1, 1, 2, 3, 4, 17, 24, 30, 74])

    def test_equal_times_split_the_same_way_in_any_order(self):
        queries = self.queries([7] * 10)
        self.assertEqual(data.split_by_time(queries), data.split_by_time(queries[::-1]))
        self.assertEqual(sorted(data.split_by_time(queries).values()).count(data.HELD_OUT), 3)

    def test_no_queries_no_split(self):
        self.assertEqual(data.split_by_time([]), {})


class TimeRule(unittest.TestCase):
    def test_a_session_that_ended_before_the_call_in_another_family_is_a_candidate(self):
        self.assertTrue(data.is_candidate(1000, "root-a", 999, ["root-b"]))

    def test_a_session_that_ended_at_or_after_the_call_is_not(self):
        self.assertFalse(data.is_candidate(1000, "root-a", 1000, ["root-b"]))
        self.assertFalse(data.is_candidate(1000, "root-a", 1001, ["root-b"]))

    def test_a_session_of_the_asking_family_is_never_a_candidate(self):
        self.assertFalse(data.is_candidate(1000, "root-a", 10, ["root-a"]))
        self.assertFalse(data.is_candidate(1000, "root-a", 10, ["root-b", "root-a"]))

    def test_a_session_without_a_known_time_is_never_a_candidate(self):
        self.assertFalse(data.is_candidate(1000, "root-a", None, ["root-b"]))
        self.assertFalse(data.is_candidate(1000, "root-a", None, []))


class Sample(unittest.TestCase):
    def test_the_sample_depends_on_the_set_the_size_and_the_seed_only(self):
        ids = ["s%04d" % index for index in range(500)]
        sample = data.draw_sample(ids, 50, 7)
        self.assertEqual(sample, data.draw_sample(ids[::-1] + ids[:10], 50, 7))
        self.assertEqual((len(sample), len(set(sample)), sample), (50, 50, sorted(sample)))
        self.assertTrue(set(sample) <= set(ids))
        self.assertNotEqual(sample, data.draw_sample(ids, 50, 8))

    def test_a_frame_no_larger_than_the_sample_is_taken_whole(self):
        self.assertEqual(data.draw_sample(["b", "a", "b"], 2, 7), ["a", "b"])
        self.assertEqual(data.draw_sample([], 2, 7), [])

    def test_the_method_s_constants(self):
        self.assertEqual((data.SAMPLE_SIZE, data.SAMPLE_SEED, data.HELD_OUT_PERCENT, data.HAYSTACK_MAX_CHUNK_BYTES), (4000, 20261205, 30, 8192))


class HaystackProjection(unittest.TestCase):
    def test_title_description_and_each_tag_are_chunks_in_that_order(self):
        chunks = data.haystack_chunks({"title": "T", "description": "D", "tags": ["x", "y"], "fields": {"a": "not projected"}}, 8192)
        self.assertEqual([(chunk["field"], chunk["pointer"], chunk["part"], chunk["text"]) for chunk in chunks],
                         [("title", "/title", 0, "T"), ("description", "/description", 0, "D"), ("tags", "/tags/0", 0, "x"), ("tags", "/tags/1", 0, "y")])

    def test_an_empty_text_has_no_chunk(self):
        self.assertEqual([chunk["field"] for chunk in data.haystack_chunks({"title": "T", "description": "", "tags": ["", "y"]}, 8192)], ["title", "tags"])
        self.assertEqual(data.haystack_chunks({"title": "T", "description": "", "tags": ["", "y"]}, 8192)[1]["pointer"], "/tags/1")

    def test_a_record_without_a_tags_member_has_no_tag(self):
        self.assertEqual([chunk["field"] for chunk in data.haystack_chunks({"title": "T", "description": "D"}, 8192)], ["title", "description"])

    def test_a_text_is_cut_at_the_byte_bound_and_never_inside_a_character(self):
        self.assertEqual(data.split_text("abcdefghij", 4), ["abcd", "efgh", "ij"])
        self.assertEqual(data.split_text("abcd", 4), ["abcd"])
        self.assertEqual(data.split_text("a\u00e9\u00e9b", 4), ["a\u00e9", "\u00e9b"])
        self.assertEqual(data.split_text("\u20ac\u20ac", 4), ["\u20ac", "\u20ac"])
        self.assertEqual(data.split_text("a\U0001f600b", 4), ["a", "\U0001f600", "b"])
        self.assertEqual(data.split_text("", 4), [])
        for text in ("abcdefghij", "a\u00e9\u00e9b\u20ac\U0001f600" * 7):
            pieces = data.split_text(text, 5)
            self.assertEqual("".join(pieces), text)
            self.assertTrue(all(0 < len(piece.encode("utf-8")) <= 5 for piece in pieces))

    def test_a_record_of_another_form_is_refused(self):
        for document in ({"title": "T", "tags": []}, {"title": 1, "description": "D", "tags": []}, {"title": "T", "description": "D", "tags": [1]},
                         {"title": "T", "description": "D", "tags": None}, {"title": "T", "description": "D", "tags": "x"}):
            with self.assertRaises(data.Malformed):
                data.haystack_chunks(document, 8192)


class Distribution(unittest.TestCase):
    def test_nearest_rank_quantiles(self):
        self.assertEqual(data.distribution(range(1, 101)), {"count": 100, "sum": 5050, "min": 1, "p50": 50, "p90": 90, "p99": 99, "max": 100})
        self.assertEqual(data.distribution([7]), {"count": 1, "sum": 7, "min": 7, "p50": 7, "p90": 7, "p99": 7, "max": 7})
        self.assertEqual(data.distribution([]), {"count": 0})


if __name__ == "__main__":
    unittest.main()
