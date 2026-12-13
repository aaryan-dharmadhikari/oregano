# Lazy quantifiers

**Implemented.** `a*?`, `a+?`, `a??`, `a{2,3}?` parse and behave as java does, verified by
`LazyParity`: 1260 runtime cases (every input of length 0-5 over `{a,b}` for twenty patterns,
comparing verdicts, find extents and capture spans against `java.util.regex`, on both Oregano
engines), 315 staged cases, and 1260 `findPrefixOf` plus 1260 full-match capture comparisons. `LazyModelCases` adds 61,209 cases from patterns proposed by Kimi,
Ergo and Hy4, run over all inputs to length 5 over `{a,b,c}`; the one extra capture divergence it
found is java's, not Oregano's, and is recorded in §9.12 of `verification.md`. This note is kept as
the record of what the change touches and what the first three drafts of it got wrong; the sections
below were the plan, and are now the design.

## What actually landed

- `Pattern.Rep0` carries `lazyQ`, and `Regex.Lazy` wraps a quantified node so the parser does not
  have to grow a flag on every quantifier form. `PatternBuilder` decides what laziness means per
  form: `x??` is an exit-first `Alt` and needs no opcode at all; `x{n}?` has no laziness (java
  accepts it and behaves greedily); every optional copy of `x{n,m}?` is exit-first, not just the
  last one.
- `InstOp.LOOP_LAZY` keeps `LOOP`'s field convention (`out` = body, `arg` = exit) and differs only
  in runtime order. The old `nongreedy` branch in `ProgramCompiler.star` did the opposite -- it
  swapped the fields -- which would have made every loop analysis read the exit as the body. That
  was the single most useful thing the review caught, and it is why the two live side by side in
  one function with a comment.
- `BacktrackVM`: exit first, body pushed as the alternative, same `loopEntry(id) == pos` guard
  (if the body was already entered here and consumed nothing, only the exit remains).
- `CPSMatcher`: both paths try `cont(p)` before the body, and a body that matches empty returns -1
  instead of recursing (the exit has already failed at that position).
- `RE2Machine`: the exit thread is enqueued before the body thread. Queue order *is* the priority,
  and the per-position `q.contains(pc)` check is the empty-body guard, so that case needs no
  bookkeeping of its own.
- `Prog.hasLazyLoop` + `isLinearlySearchable` refusing it: Backoffs' Theorem 1 is a greedy
  argument. A lazy *finite* alternation is not a loop and stays on the fast path, which the first
  version of the predicate test got wrong by rejecting `a{0,3}?b` too.
- **A large counted repetition is a runtime-engine stress test.** `a{0,2000}?b` expands to a
  6000-instruction ALT/NOP chain, which overflowed the recursive `RE2Machine.add` closure. The
  exception was swallowed by `re2FindCaps`, so `runtimeEngine` silently restarted in the CPS
  matcher at every start position and did not finish a 256-character input in 90 s. `add` is now
  iterative above 512 instructions (recursive below, where it is a little faster), and the same
  call lowers and returns the correct match. `LazyPerfProbe` measures the remaining cost: a
  pattern that large does 20-170 ms of Pike work per search. The `X.regex` number in that table is
  not Oregano -- the macro refuses to stage this pattern and falls back to the JDK matcher -- so it
  is a useful comparison but not evidence of a fast path. `IterativeAddTests` /
  `IterativeAddParity` pin the behaviour (304 java cases), and `SplitDifferential` adds 465
  runtime + 186 staged lazy-separator comparisons.
- **A lazy loop still needs its own loop id.** `Prog.loopTable` counted only `LOOP`, so every
  lazy loop shared slot 0 and an inner lazy loop could make the outer one take its exit at the
  same position: `(a*?b*?)*?b` on `"aaabbb"` was false in `BacktrackVM` and true in java and the
  Pike VM. The table now counts both opcodes; `LoopLazyTableTests` pins it and `LazyModelCases`
  (61,209 cases) now exercises `Regex.runtimeEngine` rather than the JDK-backed `Regex.runtime`.
- **The lazy body alternative must restore the current position's loop entry.** Restoring the
  previous value made an empty body re-enter forever: `^(a*?)*?b$` on `"ab"` hung while java
  matched. The alternative now restores `loopEntry(id) = pos`, so the empty-body guard forces the
  exit. This also makes the anchored nested case `^(a*?b*?)*?$` on `"aaabbb"` finish; both are in
  `LoopLazyTableTests`.
- **Loop entries are path state, not global state.** Restoring only at loop choices let an `ALT`
  branch leak an entry into a sibling branch: `^(a*?|b)*?b$` on `"aab"` skipped a body it had not
  tried and returned false (java true). Every `loopEntry` write is now trailed and rewound to the
  mark saved in each choice point on backtracking.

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
