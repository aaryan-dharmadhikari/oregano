# Loop termination in the Prog engine

The Prog engines (`BacktrackVM` at runtime, `BacktrackingProgMatcher` when staged) execute
a flat instruction graph rather than a recursive descent, so "does this regex terminate?"
is a question about a control-flow graph — and it can be decided statically, at compile
time, instead of being argued informally in a comment about "the empty-iteration guard".

`ProgAnalysis` decides it. This note states the property, the analysis, what the answer
buys, and what it does not.

## The property

`Prog` is an `IArray[Inst]` in which every instruction names its successor(s) in `out`
(and `arg` as well for the two-way opcodes `ALT`, `ALT_MATCH`, `LOOP`); `MATCH` and `FAIL`
are terminal. Exactly four opcodes advance the input position — `RUNE`, `RUNE1`,
`RUNE_ANY`, `RUNE_ANY_NOT_NL` — and nothing ever moves it backwards, so along any
execution `pos` is monotone non-decreasing and bounded by `input.length`.

Call the `LOOP` instruction at `pc` **consuming** when every path in the CFG from `pc`
back to `pc` contains at least one of those four rune opcodes.

> **Theorem (consuming loops terminate).** Let `L` be a loop that is consuming. Along any
> single execution path, `L` performs at most `input.length` iterations: each iteration
> advances `pos` by at least one, `pos` never decreases, and `pos ≤ input.length`.

Because positions are monotone, termination of the whole program reduces to the loops: every
cycle in a compiled `Prog` passes through a `LOOP` head (the only back edges the compiler
ever patches are `ProgramCompiler.star`'s `patch(body.out, loopHead)`, and `cat`/`alt` only
patch forward), so a path that never revisited a loop head would be straight-line and
finite. A path that ran forever would have to re-enter some loop head infinitely often; a
`Consumes` loop cannot, because each visit advances `pos`, and a `Guarded` one is broken off
by the runtime guard after at most one empty iteration.

The bound is per *path*, not per program: `loopEntry` is trailed and restored on
backtracking, so a loop may be re-run from a different position many times over. See
[What this does not prove](#what-this-does-not-prove).

## The three verdicts

`ProgAnalysis.loopSafety(prog): List[LoopFinding]` returns exactly one finding per `LOOP`
instruction, ordered by instruction index (deterministic output, no mutation of the `Prog`,
no dependencies beyond the standard library):

| verdict | meaning |
|---|---|
| `Consumes` | no zero-width cycle through the head exists: every iteration consumes input, so the loop terminates on its own (the theorem above) |
| `Guarded` | a zero-width cycle through the head *does* exist — the body is nullable, and termination rests on the runtime empty-iteration guard |
| `Unreachable` | `prog.start` cannot reach the head at all; the loop is dead code |

A `Guarded` finding carries the offending cycle (`cycle`: instruction indices, starting and
ending at the head; `cycleOps`: the opcode names on it), so a report says *why* rather than
just "nullable". `Guarded` is deliberately not called `Consumes`: the loop does not consume,
and pretending otherwise is exactly the error this analysis exists to prevent.

`ProgAnalysis.assertSafe(prog)` throws `IllegalStateException` with a one-line-per-loop
description when any loop is neither `Consumes` nor `Guarded`. It treats `Unreachable` as a
failure on purpose: `ProgramCompiler` never emits dead instructions, so a dead loop in
compiled output is a code-generation bug, not a harmless one. On every program in the test
corpus `assertSafe` is a no-op — compiled output is always at worst `Guarded`.

## The analysis

1. **Successors.** `MATCH`/`FAIL` have none; `ALT`, `ALT_MATCH`, `LOOP` have both `out` and
   `arg`; every other opcode has `out`. The analysis treats the two edges of a `LOOP`
   symmetrically — a bare `Prog` does not record which field is the body and which the exit
   (`star` puts the body in `out` when greedy and in `arg` when lazy), and it does not need
   to.
2. **Reachability** from `prog.start` gives the live subgraph; a loop head outside it is
   `Unreachable`.
3. **Dominators** of the live subgraph by the usual iterative dataflow fixpoint.
4. **Natural loop** of the head `h`: `{ n | h dominates n, and n can reach h }`.
5. **Zero-width search.** Restrict to that natural loop, keep only edges whose *source* is
   not a rune opcode, and breadth-first search from `h`; the first time the search returns
   to `h`, the path is a witness cycle and the verdict is `Guarded`. No return to `h` means
   `Consumes`.

Step 4 is not decoration — it is what keeps an inner loop honest. In `((a*)b)*c` the inner
`a*` *can* return to its own head at zero cost, but only by leaving through its exit, running
an enclosing iteration and being re-entered by the outer back edge. The enclosing head is not
dominated by the inner head, so that path is not inside the inner loop's natural loop and is
not counted against it. The inner loop is `Consumes` (its body is a literal `a`) and the
outer loop is `Consumes` too (every iteration matches `b`). Without the dominance restriction
the inner loop would be misreported as `Guarded`, and the verdicts would stop corresponding
to the thing that matters: whether *this* loop can spin.

## Worked example: `(a*)*`

`(a*)*` compiles (with the capture group) to seven instructions:

```
0   fail
1   cap 2 -> 3
2   rune1 "a" -> 3
3   loop -> 2, 4
4   cap 3 -> 5
5   loop -> 1, 6
6   match
```

- Loop `3` (the inner `a*`): its natural loop is `{2, 3}`; every way back to `3` crosses
  `rune1 "a"`, so `Consumes`.
- Loop `5` (the outer `*`): its natural loop is `{1, 2, 3, 4, 5}` and the cycle
  `5 → 1 → 3 → 4 → 5` (`LOOP → CAPTURE → LOOP → CAPTURE → LOOP`) contains no rune opcode.
  An empty body match returns to `5` at the same `pos`, so the verdict is `Guarded` and the
  witness is exactly that cycle.

That is the loop `BacktrackVM.loopEntry` exists for: arriving back at `5` at the position
already recorded for it means the iteration matched empty, so the machine takes the exit edge
instead of spinning. The recursive/CPS path gets the same behaviour from its `next != p`
check in `Pattern.Rep0`.

## What it proves

- **Every `Consumes` loop terminates on its own**, in any engine, on any input: at most
  `input.length` iterations, by monotonicity of `pos`.
- **Every `Guarded` loop relies on the runtime empty-iteration guard**, and the analysis says
  so explicitly. Per entry it still performs at most `input.length + 1` iterations: an
  iteration either advances `pos`, or matches empty — and re-entering the head at the same
  position is exactly what the guard turns into an exit. That dependency is not a hole
  in the argument: the guard is implemented in both engines (`loopEntry` in `BacktrackVM`,
  `next != p` in `CPSMatcher.Rep0`) and the two are cross-checked exhaustively —
  `BacktrackVMDifferentialTests` compares them on *every* string up to length 4–6 (3 727
  cases over 13 patterns, including the nullable bodies `(b*)*bc`, `(a*)*b`, `((b*)*)*bc`,
  `((a*)b*)*bc`), and `RegexPropertyTests` does the same against `java.util.regex` on
  generated patterns.
- **Compiled output never contains dead loops**: `assertSafe` passes on every pattern in the
  corpus (32 patterns lifted from the staged-matcher, fuzz and probe suites, plus 200 random
  patterns from the property test).

## Corpus results

Every loop in 28 of the 32 cross-check patterns is `Consumes`. The exceptions are exactly the
nullable bodies, and the analysis names the enclosing loop rather than the inner one:

| pattern | loops | verdicts |
|---|---:|---|
| `(a*)*` | 2 | inner `a*` Consumes, outer **Guarded** |
| `(a*)*b` | 2 | inner Consumes, outer **Guarded** |
| `(b*)*bc` | 2 | inner Consumes, outer **Guarded** |
| `(b*)*(ab)*c` | 3 | `b*` Consumes, `(b*)*` **Guarded**, `(ab)*` Consumes |
| `((a\|aa)*b*)*c` | 3 | 2 Consumes, outer **Guarded** |
| `((a*)b)*c` | 2 | both Consumes |
| `(a+)*` | 2 | both Consumes — the body is `a a*`, which is *not* nullable |

`(a+)*` is the instructive one: a nullable sub-expression (`a*`) inside a body does not make
the body nullable, because each iteration must still match its leading `a`. Only the body's
own ability to match the empty string matters, and that is what the zero-width search over
the natural loop computes.

## What this does not prove

- **No complexity bound.** Termination is not efficiency. `(a+)+b` has nothing but consuming
  loops and still walks exponentially many paths on `"a" × 20`
  ([backoffs-completeness.md](backoffs-completeness.md) §3). The analysis says the search
  tree is finite, never that it is small; Oregano has no ReDoS mitigation.
- **Nothing about the linear engine.** `RE2Machine` / `StagedMachine` do not execute a `Prog`
  at all, so this analysis is silent about them.
- **Nothing about stack safety.** `CPSMatcher` recursing once per iteration overflows the
  stack around `n ≈ 131 072` on `a*` (`EngineStackRobustnessTests`); that is a different
  property of a different engine, and `BacktrackVM`'s explicit choice stack is why it does
  not have it.
- **It is a property of the compiled graph, not of the source regex.** It trusts that `out`
  and `arg` are the real successors. It is not a verifier for arbitrary hand-built `Prog`s,
  and it does not re-derive the CFG from the AST (the property test uses the AST only as an
  independent oracle for the nullable-body case).
- **`Guarded` is not a safety claim by itself.** It is a statement about *where* the
  termination obligation lives: a `Guarded` loop terminates only because the engine guards
  it. An engine that ran a `Guarded` loop without the guard would spin.
- **Anchors and empty-width instructions** (`EMPTY_WIDTH`, `CAPTURE`, `NOP`) are zero-width
  by construction and are treated as such; the `startCond` prefix that `Prog.startCond`
  inspects does not change the argument, because it is straight-line.

## Using it

```scala
val prog = ProgramCompiler.compileRegexp(pattern, groupCount)
ProgAnalysis.loopSafety(prog)   // List[LoopFinding], one per LOOP, ordered by pc
ProgAnalysis.assertSafe(prog)   // throws IllegalStateException if a loop is Unreachable
```

It is not called from `compileRegexp`: the check is for tests and analysis tools today, and
wiring it in would be a no-op on every pattern the compiler can currently produce. The tests
live in `ProgAnalysisTests` (`oregano/testOnly oregano.internal.ProgAnalysisTests`) and are
java-free, so they run on JVM, JS and Native.
