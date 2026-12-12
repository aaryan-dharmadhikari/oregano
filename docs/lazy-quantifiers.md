# Lazy quantifiers: what it would take

`a*?`, `a+?`, `a??`, `a{2,3}?` are rejected by the parser today, and that rejection is deliberate:
see the comment above `postfixOps` in `parser.scala` and the pins in `ParserDifferential`. This note
records why it is not a one-line acceptance and what the change actually touches, so the work can be
done in one pass instead of rediscovered.

## What laziness is

A quantifier picks how much to consume. Greedy takes as much as it can and gives back on failure;
lazy takes as little and takes more on failure. It changes which *alternatives are tried first*, so
it changes the answer whenever more than one split satisfies the rest of the pattern.

Measured, not assumed -- `java.util.regex` on JDK 21, `find` unless stated:

| pattern | input | greedy | lazy |
|---|---|---|---|
| `a*` / `a*?` | `aaa` | `(0,3)` `"aaa"` | `(0,0)` `""` |
| `a?` / `a??` | `aaa` | `(0,1)` `"a"` | `(0,0)` `""` |
| `a{2,3}` / `a{2,3}?` | `aaaa` | `(0,3)` `"aaa"` | `(0,2)` `"aa"` |
| `a*b` / `a*?b` | `aaab` | `(0,4)` `"aaab"` | `(0,4)` `"aaab"` |
| `(a+)+?` | `aaa` | -- | `(0,3)`, group 1 `"aaa"` |

Three things that table teaches, all of which caught a wrong assumption while writing this note:

- **Laziness does not move the start position.** `a*?b` on `"aaab"` still finds at 0: the attempt
  begins at 0, and `b` forces `a*?` to expand until it matches. Greedy and lazy agree here.
- **`matches` verdicts are usually identical.** `a*?` on `"aaa"` matches, because `matches` has to
  consume the whole input either way. A differential that compares only verdicts would pass against
  a completely wrong implementation.
- **A greedy part can swallow the difference.** `(a+)+?` on `"aaa"` reports group 1 `"aaa"`, because
  only the *outer* `+` is lazy and the inner `a+` takes everything in its single iteration. To see a
  split, both parts have to be lazy: `(a+?)(a+?)` finds `(0,2)`.

So the visible evidence of laziness is match *extent* and capture spans, which is what the suites
below compare.

## Why it is not a parser flag

The parser lowers `*`, `+`, `?` and `{n,m}` to `Rep0`, `Rep1`, `Opt`, `Exactly`, `AtLeast`,
`Between` (`PatternBuilder` expands the counted forms). There is no node that carries "try the short
alternative first", and every engine decides order for itself:

1. **`Pattern.Rep0(pat, idx)`** gains `lazyQ: Boolean` (and `ToExpr` follows). Counted forms are
   *expanded*, so `a{2,3}?` becomes three copies with the last one optional-and-lazy: the expansion
   has to know which copy is the optional tail.
2. **`ProgramCompiler`**: `InstOp.LOOP` currently means "body first, exit on backtrack". Lazy needs
   the reverse. Cleanest is a second opcode, `LOOP_LAZY`, rather than swapping `out`/`arg`, because
   the engines read `out` as the body explicitly and the loop-entry guard (`loopEntry(id) == pos`,
   "body matched empty, exit instead of spinning") assumes that direction.
3. **`BacktrackVM.run`**: `LOOP_LAZY` pushes the *body* as the backtrack alternative and continues
   at the exit. The empty-body guard still applies, in the other direction: with laziness, exiting is
   the default, so the guard has to prevent re-entering a body that consumed nothing.
4. **`CPSMatcher`**: builds continuations from the AST rather than the program, so the ordering is
   `k(exit)` applied before `k(body)`; and its budgeted path has the same shape.
5. **`RE2Machine`**: the queue *is* the priority order. Greedy adds the body thread before the exit
   thread; lazy adds the exit thread first. This is also where the "stop seeding start threads once
   a match exists, then drain" rule in `find` has to be re-checked: leftmost-first is what makes
   `find`'s answer match java's, and laziness changes which thread wins inside one start position.
6. **`BacktrackingProgMatcher`** (the staged macro): generated code for `LOOP_LAZY`, plus
   `isLinearlySearchable` must return **false** for any program containing one. Backoffs' Theorem 1
   is a greedy single-pass argument; a lazy loop in the fast path would be silently wrong. Delegating
   is correct, so that is the safe side of the choice.

## Tests to write first

Written before the implementation, in this order, so each engine is pinned as it is changed:

- **`LazyParity`** (JVM): pattern corpus × every input of length 0-5 over `{a,b}`; compare
  `matches`, `findPrefixOf`, `findFirstIn`, `split` and capture spans to `java.util.regex`. Verdicts
  alone prove nothing (see the table above); the `findFirstIn` extent and the spans are the test.
- **`LazyAgreement`** (shared): the three engines agree with each other on the same corpus, without
  java — the invariant-1 style check, which must hold on JS and Native too.
- **`LazyBackoffs`**: `isLinearlySearchable` is false for every corpus pattern containing `?` after a
  quantifier, so the staged path cannot take a greedy shortcut.
- **A scaling check**: `a*?b` on `"a" * n` must stay linear in the linear engine — laziness should
  not turn a Pike VM pass into a restart per position.

## Traps

- A new `LOOP_LAZY` opcode is not `InstOp.LOOP` to any existing `match`, so it silently escapes every
  place that reasons about loops: `isLinearlySearchable` (which walks `inst.op == InstOp.LOOP`),
  `bodyNeedsRecursivePath`, and the staged codegen's loop case. Adding an opcode means grepping for
  `InstOp.LOOP` and deciding at each site, not just at the places compilation touches.

- `ParserDifferential` currently *pins* the rejection. Those pins are the first thing to update: they
  assert the gap is still accurate, so the suite will fail the moment laziness lands, which is the
  intended behaviour, not a regression to work around.
- Do not accept `a*?` without implementing it. Reading it as greedy `(a*)?` changes the language
  (`a+?b` would then accept `"b"`), which is why the parser rejects it loudly today.
- java's `matches` for a lazy pattern still has to consume the whole input, so a differential that
  only compares `matches` verdicts will look identical to greedy and hide a wrong implementation.
  Compare `findFirstIn` extent and captures too.

## Effort

Roughly: parser and AST (small), compiler and three engines (the real work, one careful pass each),
staged codegen plus the predicate (small but must be conservative), and the four suites above.
Two sessions of this size, with the branch green between them: land the parser, AST, compiler and
`BacktrackVM` behind an engine-agreement test first, then add `CPSMatcher`, `RE2Machine` and the
staged path.
