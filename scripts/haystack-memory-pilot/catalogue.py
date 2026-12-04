"""Every scenario by name: the development set and the held-out set."""
import heldout
import scenarios

SCENARIOS = {**scenarios.SCENARIOS, **heldout.SCENARIOS}
if len(SCENARIOS) != len(scenarios.SCENARIOS) + len(heldout.SCENARIOS): raise RuntimeError('a scenario name is used twice')
