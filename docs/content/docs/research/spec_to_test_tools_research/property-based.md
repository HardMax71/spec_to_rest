---
title: "Property-based testing"
description: "How to generate requests that reach the behavior you want to test."
---

Pick two positive integers for a loan request. What are the chances that one names
an available copy and the other names a member? A generator can make thousands of
requests without reaching a single successful checkout.

## Generate a useful starting state

For a successful loan, choose a member and an available copy from the model. For a
negative test, keep the copy valid and deliberately choose a nonmember. Keeping all
but one condition true makes a refusal easier to diagnose.

[Hypothesis state machines](https://hypothesis.readthedocs.io/en/latest/stateful.html)
offer rules for actions, bundles for generated values, preconditions for deciding when
to act and invariants for checks across steps. A bundle can remember identifiers from
prior actions. An identifier in a bundle can outlive the loan it once described.
Consult the model when deciding whether it is still active.

## Try a small state machine

This complete Python example uses a dictionary as a stand-in for a key-value service.
Save it in `test_loans.py` in an environment with Hypothesis and pytest, then run
`pytest test_loans.py`. Replace the three dictionary operations on `self.store` with
calls to a disposable service when you have one.

```python
from hypothesis import strategies as st
from hypothesis.stateful import RuleBasedStateMachine, invariant, rule

copies = st.integers(min_value=1, max_value=3)
readers = st.sampled_from(["Ann", "Ben"])


class Desk(RuleBasedStateMachine):
    def __init__(self):
        super().__init__()
        self.store = {}
        self.expected = {}

    @rule(copy=copies, reader=readers)
    def borrow(self, copy, reader):
        if copy not in self.expected:
            self.store[copy] = reader
            self.expected[copy] = reader

    @rule(copy=copies)
    def return_copy(self, copy):
        if copy in self.expected:
            del self.store[copy]
            del self.expected[copy]

    @invariant()
    def check_loans(self):
        for copy in range(1, 4):
            assert self.store.get(copy) == self.expected.get(copy)


TestDesk = Desk.TestCase
```

Insert `self.store.clear()` just before the assignment in `borrow`. A second loan
can now erase the first. The invariant checks the actual reader on every copy after
a step. Hypothesis tries to shrink a failure to a simpler example. The exact history
can vary. With a real server, reset data between histories and release resources in
`teardown`.

## Other ways to generate

[Schemathesis](https://schemathesis.readthedocs.io/en/stable/explanations/stateful/)
can reuse response values across API calls. [QuickCheck state machines](https://github.com/stevana/quickcheck-state-machine)
make the model transitions explicit. In either case distinguish the source of the
next value from the rule for deciding whether the reply was correct.
[Model-based testing](/research/spec_to_test_tools_research/model-based) explores
the second question.
