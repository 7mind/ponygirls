"""Tests of the sanity set of public pairs. Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import os
import unittest

import judge_sanity

LONG = "A line of the section's text that is long enough to count, said several times over. " * 5


def text_of(title, sections):
    return "# %s\n\nAn introduction.\n\n" % title + "".join("## %s\n\n%s\n\n" % (heading, body) for heading, body in sections)


class Document(unittest.TestCase):
    def test_a_title_and_the_sections_of_the_second_level_with_the_text_below_them(self):
        title, sections = judge_sanity.document("intro\n# The title\n\ntext\n\n## One\n\nfirst\n### Deeper\nstill first\n\n## Two\nsecond\n# Another title\nnot of a section\n## Three\nthird\n")
        self.assertEqual(title, "The title")
        self.assertEqual(sections, [("One", "first\n### Deeper\nstill first"), ("Two", "second"), ("Three", "third")])

    def test_a_line_inside_a_code_fence_is_no_heading(self):
        title, sections = judge_sanity.document("```\n# not a title\n## not a section\n```\n# Title\n## One\nbefore\n~~~\n## still text\n~~~\nafter\n")
        self.assertEqual(title, "Title")
        self.assertEqual(sections, [("One", "before\n~~~\n## still text\n~~~\nafter")])

    def test_a_text_without_a_title_has_none(self):
        self.assertEqual(judge_sanity.document("## One\ntext\n"), (None, [("One", "text")]))


class Passage(unittest.TestCase):
    def test_the_leading_whole_lines_that_fit(self):
        line = "x" * 500
        self.assertEqual(judge_sanity.passage("\n".join([line, line, line])), line + "\n" + line)
        self.assertEqual(judge_sanity.passage("short\ntext"), "short\ntext")

    def test_a_first_line_that_does_not_fit_is_cut(self):
        self.assertEqual(judge_sanity.passage("y" * 5000 + "\nmore"), "y" * judge_sanity.PASSAGE_MAX_CHARS)

    def test_no_passage_is_longer_than_the_bound(self):
        for text in ("z" * 1200 + "\n" + "z", "z" * 1199 + "\n" + "z", "\n".join(["w" * 99] * 40)):
            self.assertLessEqual(len(judge_sanity.passage(text)), judge_sanity.PASSAGE_MAX_CHARS)


class Eligible(unittest.TestCase):
    def test_a_document_needs_a_title_and_a_section_whose_text_is_long_enough(self):
        texts = {"a/one.md": text_of("One", [("Long", LONG), ("Short", "too short")]), "a/two.md": text_of("Two", [("Short", "too short")]),
                 "a/three.md": "## Long\n\n%s\n" % LONG, "a/four.md": text_of("Four", [("", LONG)])}
        self.assertEqual(judge_sanity.eligible(texts), {"a/one.md": ("One", [("Long", judge_sanity.passage(LONG.strip()))])})


class Draw(unittest.TestCase):
    def setUp(self):
        self.documents = judge_sanity.eligible({"%s/%d.md" % (directory, number): text_of("Title %s %d" % (directory, number), [("Heading %d" % part, "%s %d %d. " % (directory, number, part) + LONG) for part in range(3)])
                                                for directory in ("a", "b", "c/d") for number in range(8)})

    def test_each_drawn_document_gives_a_related_pair_and_an_unrelated_twin_of_another_directory(self):
        pairs = judge_sanity.draw(self.documents, 10, 7)
        self.assertEqual(len(pairs), 20)
        self.assertEqual(len({pair["query_of"] for pair in pairs}), 10)
        for related, unrelated in zip(pairs[0::2], pairs[1::2]):
            self.assertEqual((related["kind"], unrelated["kind"]), (judge_sanity.RELATED, judge_sanity.UNRELATED))
            self.assertEqual((related["query"], related["query_number"]), (unrelated["query"], unrelated["query_number"]))
            title, sections = self.documents[related["query_of"]]
            self.assertIn((related["query"][len(title) + 2:], related["passage"]), sections)
            self.assertTrue(related["query"].startswith(title + ": "))
            self.assertEqual(related["passage_of"], related["query_of"])
            self.assertNotEqual(os.path.dirname(unrelated["passage_of"]), os.path.dirname(unrelated["query_of"]))
            self.assertIn(unrelated["passage"], [passage for _, passage in self.documents[unrelated["passage_of"]][1]])
        self.assertEqual(len({pair["id"] for pair in pairs}), 20)

    def test_the_draw_is_the_same_for_the_same_seed_and_another_for_another(self):
        self.assertEqual(judge_sanity.draw(self.documents, 10, 7), judge_sanity.draw(dict(reversed(list(self.documents.items()))), 10, 7))
        self.assertNotEqual(judge_sanity.draw(self.documents, 10, 7), judge_sanity.draw(self.documents, 10, 8))

    def test_documents_of_one_directory_give_no_set(self):
        with self.assertRaises(ValueError):
            judge_sanity.draw({path: value for path, value in self.documents.items() if path.startswith("a/")}, 4, 7)


class Figures(unittest.TestCase):
    def test_the_figures_of_a_grading(self):
        pairs = [{"query_number": number, "kind": kind} for number in range(4) for kind in (judge_sanity.RELATED, judge_sanity.UNRELATED)]
        #         related, unrelated: above; equal; below; the related one without a grade
        grades = [3, 0, 2, 2, 1, 2, None, 0]
        self.assertEqual(judge_sanity.figures(pairs, grades), {
            "pairs": 8, "answers_without_a_grade": 1, "share_of_answers_without_a_grade": 0.125,
            judge_sanity.RELATED: {"graded": 3, "mean_grade": 2.0, "pairs_by_grade": [0, 1, 1, 1]},
            judge_sanity.UNRELATED: {"graded": 4, "mean_grade": 1.0, "pairs_by_grade": [2, 0, 2, 0]},
            "twins_compared": 3, "related_above_its_twin": 1, "related_equal_to_its_twin": 1, "related_below_its_twin": 1, "share_related_above_its_twin": 1 / 3})

    def test_a_grading_without_any_grade_has_no_mean_and_no_share(self):
        pairs = [{"query_number": 0, "kind": judge_sanity.RELATED}, {"query_number": 0, "kind": judge_sanity.UNRELATED}]
        result = judge_sanity.figures(pairs, [None, None])
        self.assertEqual((result["share_of_answers_without_a_grade"], result[judge_sanity.RELATED]["mean_grade"], result["twins_compared"], result["share_related_above_its_twin"]), (1.0, None, 0, None))


if __name__ == "__main__":
    unittest.main()
