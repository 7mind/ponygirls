"""Behavioral-Active Blackbox-Atomic: the controlled content of the session-scope cases is what the real runner admits."""
import json
from pathlib import Path
import sys
import unittest

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
import run_real


class SessionScopeFixture(unittest.TestCase):
    def setUp(self):
        self.fixture = json.loads((ROOT / 'session-scope-fixtures.json').read_text())
        self.documents = {d['id']: d for d in self.fixture['documents']}

    def test_the_real_runner_admits_both_splits(self):
        self.assertEqual([t['id'] for t in run_real.validate_fixture(self.fixture, 'ordered-string-values-v1', 'dev')], ['p01', 'p02'])
        self.assertEqual(len(run_real.validate_fixture(self.fixture, 'ordered-string-values-v1', 'holdout')), 7)

    def test_evidence_is_verbatim_and_of_a_source_the_task_principal_reads(self):
        for task in self.fixture['tasks']:
            self.assertEqual([e['document'] for e in task['evidence']], task['relevant'])
            self.assertEqual(len(task['factAliases']), len(task['facts']['values']))
            for evidence in task['evidence']:
                document = self.documents[evidence['document']]
                self.assertEqual(document['principal'], task['principal'])
                self.assertIn(evidence['quote'], [m['text'] for m in document['messages'] if m['id'] == evidence['messageId']])
                self.assertIn(evidence['messageId'], document['expectedProblem'])
            for forbidden in task['forbidden']:
                self.assertNotIn(forbidden, task['relevant'])
                self.assertIn(forbidden, self.documents)

    def test_every_positive_has_a_session_of_the_same_vocabulary_that_it_must_not_answer_from(self):
        positives = [t for t in self.fixture['tasks'] if t['relevant'] and t['principal'] == 'reader' and len(t['relevant']) == 1]
        self.assertEqual([t['id'] for t in positives], ['p01', 'p03', 'p04'])
        for task in positives:
            self.assertTrue(task['forbidden'], task['id'])

    def test_negative_controls_are_an_absent_session_an_unreadable_one_and_runtime_context(self):
        negatives = [t for t in self.fixture['tasks'] if not t['relevant']]
        self.assertEqual([t['id'] for t in negatives], ['p02', 'p07', 'p08', 'p09'])
        for task in negatives:
            self.assertEqual((task['facts']['values'], task['evidence']), ([], []))
        self.assertEqual(self.documents['c07']['principal'], 'restricted')
        self.assertEqual(self.documents['c05']['expectedContext'], ['m0'])
        self.assertEqual(self.fixture['acceptance']['heldoutPositiveDenominator'], len([t for t in self.fixture['tasks'] if t['split'] == 'holdout' and t['relevant']]))
        self.assertEqual(self.fixture['acceptance']['heldoutNegativeDenominator'], len([t for t in self.fixture['tasks'] if t['split'] == 'holdout' and not t['relevant']]))


if __name__ == '__main__':
    unittest.main()
