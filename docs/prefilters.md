# Prefilters: why java survives the worst cases, and what Oregano now does about it

## The measurement that started this

`(?:a+)+b` on `"a" * 24`, `matches` semantics, one core:

| engine | verdict | time |
|---|---:|---:|
| `java.util.regex` | false | 0.024 ms |
| `BacktrackVM` | false | 541 ms |
| `CPSMatcher` | false | 1,574 ms |

Java is not three orders of magnitude better at backtracking. It runs the same
exponential search — `(a+)+b` on a long `"a"` input is a well-known java hang. The
difference is that java **never enters the search**: for a pattern with a required
literal (`b` here), `Pattern.compile` builds a `Slice`/`Bm` node above the match tree, so
the first thing the matcher does is look for `b` in the input. There is none, so the
answer is one linear scan.

Oregano had no such node. Every rejection cost 2ⁿ states.

## What was added

`Prefilter` (`oregano/shared/src/main/scala/oregano/internal/Prefilter.scala`): a
necessary condition computed once from the compiled `Pattern`, and checked before any
engine runs.

```
Prefilter(minLength: Int, prefix: String, suffix: String, required: Set[Int])
```

- `required` — literal characters that **must all** occur. `Lit(c)` requires `c`;
  `Cat` unions its children; `Alt` **intersects**, because only what both branches need
  is needed; `Rep0`/`Opt` contribute nothing.
- `prefix`/`suffix` — literal strings the match must start/end with. Built by walking a
  `Cat` from the left/right, and stopping at the first element that is not a pure
  literal *or* can match empty (`(abc)*d` can start with `a` or `d`, so it has no
  prefix). Zero-width assertions do not stop the walk (`^abc` does start with `abc`).
- `minLength` — shortest possible match: sum across `Cat`, minimum across `Alt`, `n ×`
  for exact repeats.

Three entry points, so the check matches the semantics:

| predicate | used by | claims |
|---|---|---|
| `mayFullMatch` | `matches` | length, required chars, prefix **and** suffix |
| `mayStartMatch` | `lookingAt` / `findPrefixOf` | length, required chars, prefix |
| `mayContainMatch` | `find` | length, required chars |

## Where it is applied

Runtime engines: `CPSMatcher.matches` / `matchesWithCaps` / `findPrefix` / `find`,
`BacktrackVM.matches` / `find`, `RE2Machine.matches`. The `Prog` carries the prefilter
(`Prog.prefilter`, set by `ProgramCompiler.compileRegexp`), so every `Prog`-based engine
gets it for free.

Staged path — the production one. `Prog`'s `ToExpr` splices the prefilter into the
generated code, and `BacktrackingProgMatcher.genMatcher` / `genMatcherWithCaps` /
`genPrefixFind` check it before the compiled automaton runs. For `genPrefixFind` the
check is guarded by `startPos == 0`, because the prefix claim is about position 0.

## Result

Same inputs, after:

| pattern (n = 24) | `BacktrackVM` before | after | `CPSMatcher` before | after |
|---|---:|---:|---:|---:|
| `(?:a+)+b` | 541 ms | **0.39 ms** | 1,574 ms | **1.6 ms** |
| `(a*)*b` | 1,573 ms | **0.007 ms** | 1,685 ms | **0.047 ms** |
| `(a|aa)*c` | 21 ms | **0.007 ms** | 29 ms | **0.041 ms** |

Staged (macro) path, whose "before" is the JMH figure of 3.4 ms at n = 20 for
`(?:a+)+b`: after, every one of `(?:a+)+b`, `(a+)+b`, `(a*)*b`, `(a|b)*#`, `[a-z]*#`
lands at **0.03–0.05 ms** at n = 24, independent of n. The exponential is gone from these
inputs — not because the search got better, but because it no longer starts.

## What this does not do

- **No help when the required characters are present.** `(?:a+)+b` on `"a"*20 + "b"`
  still walks the 2²⁰ states. This is a filter for the rejection case, which is the
  common one for a failing match, and nothing more. Theorem 2's exponential is untouched.
- **It is not a Boyer–Moore search.** Java's `Bm` node skips through the input; this
  scans once per required character set intersection, O(n) per call, which is enough for
  the cases measured but is not the same machine.
- **No first-character bitmap.** Java's `First`/`Start` node rejects before reading the
  input at all when the first character cannot begin a match; that would help
  `[a-z]*#`-style patterns slightly and is not implemented.
- **Verdicts are unchanged by construction** — the predicates are necessary conditions
  — and that is checked in two ways: `PrefilterTests` asserts the analysis itself on
  the shapes that are easy to get wrong (a leading element that can match empty, an
  alternation's intersection, an optional inside a prefix), and the engine-agreement
  suites compare 1,000 generated cases per property against `java.util.regex`, so a
  wrong condition shows up as a lost match, not as a slow one.

## What the bench found instead

`docs/pathology-report.md` (from `benchmark/.../PathologyBench.scala`) sweeps thirty
patterns on two input families and separates "fast because the prefilter fired" from
"fast because the algorithm is linear". Two families that the prefilter *cannot* help
with turned up — `(a?){12}b` and `(a|a?){8}b` on an input that contains the required
literal — where `BacktrackVM` grows 247× and 448× per two characters of input.

On both, `RE2Machine` is linear (1.0–1.2×).

## Budgeted fallback to the linear engine

`BacktrackVM.matches` and `find` run under a step budget and, if it is exhausted, finish
the program on `RE2Machine`:

```scala
budget = max(20_000, 8 × n × numInst)      // the linear requirement, with 8x headroom
```

The budget has to scale with the input, because a *linear* backtracker still needs
O(n · program) steps; a flat number either cuts off legitimate long matches or wastes
milliseconds before falling back on short ones. Measured on `(a|a?){8}b`: at 64× headroom
the budget is ~1.1M steps and the hand-off costs 1.4 ms; at 8× it is ~0.14M and costs
0.8 ms, with every test green. Factor 8 is the knob — lower is a faster fallback and less
room for a search that legitimately revisits states.

Result on the two families the prefilter cannot touch (input contains the required
literal):

| pattern | before | after |
|---|---|---|
| `(a?){12}b` | 247× per two characters | flat ~0.8 ms |
| `(a\|a?){8}b` | 448× per two characters | flat ~0.8 ms |

`find` now makes one unanchored Pike pass after a hand-off, not one anchored run per start
position. That removes the quadratic fallback described below while keeping the search
bounded.

`CPSMatcher` got the same treatment, budgeted on `Pattern` node count rather than lowered
instructions — cheaper, because a counted repetition expands to far more instructions
than nodes: `(a|a?){8}b` now costs 0.25 ms there against 0.80 ms in `BacktrackVM`.
`matchesWithCaps` is budgeted too: the Pike VM threads a capture array per thread, so it
can report spans as well as verdicts (`RE2Machine.matchesWithCaps`). `CaptureFallbackTests`
forces the hand-off with a budget of one step and checks the spans against
`java.util.regex` exactly, on six patterns whose captures are unambiguous — so "captures
still work after the hand-off" is a tested claim, not an assumption.

**The old hole:** a program containing a zero-width assertion could not fall back because
`RE2Machine` could not lower `EMPTY_WIDTH`. The Pike VM now evaluates the assertion in its
epsilon closure, so those programs use the same bounded hand-off; the backtracker only runs
unbudgeted if the Pike VM throws for a genuinely unsupported instruction.

## The staged path

The staged matcher inlines the backtracker, so none of the above applied to `X.regex`.
Measured with `benchmark/.../StagedRedosProbe.scala`, on inputs that satisfy every
necessary condition the prefilter knows (start with `a`, end with the required literal,
contain it), so the filter cannot hide the search:

| pattern | n=12 | n=18 | n=22 |
|---|---:|---:|---:|
| `(?:a+)+b` | 2.2 ms | 8.6 ms | 31.6 ms |
| `(a*)*b` | 1.4 ms | 18.0 ms | 51.6 ms |

Growing ~2× per two characters, unbounded — the production path was the one left exposed.

Splicing a `Prog` into user code is not possible (its instructions are package-private),
so the fix is a static decision plus a runtime delegate:
`BacktrackingProgMatcher.isLinearlySearchable` accepts a program only if no loop body
contains a nested loop or a variable-width alternation (a one-character alternation like
`(a|b)` is fixed width and stays staged). Anything else is emitted as a call into
`Regex.runtimeEngine`, which runs `BacktrackVM` — budgeted, with the linear hand-off — so
the same inputs come out flat at 1.6–6 ms regardless of `n`.

Measured with `benchmark/.../StagedFastPathProbe.scala`: at n = 4096, `(a|b)*c` 0.56 ms,
`(abc)*d` 0.74 ms, `[a-z]*#` 1.29 ms — against 4.01 ms for the same `(a|b)*c` on the
runtime matcher, so the shapes the rule keeps staged really do stay on the fast path. At
n = 16 384 `(a|b)*c` is 3.2 ms staged against 11.6 ms delegated.

That predicate decides *which engine* runs, never the answer: the linear engine and the
backtracker agree on every program without a zero-width assertion, which is invariant 1 of
`docs/verification.md`.

## Next, in order of value

1. **Boyer–Moore for the required literals.** The prefilter scans per character
   (`hasAllRequired`); a Horspool skip over the longest required literal would cut the
   constant on long inputs where the filter passes but the engine then fails fast.
2. **`First`-style bitmap**: done — `Prefilter.first` now rejects on `input.charAt(0)`
   (java's `First` node), capped at 64 characters so `.` and large classes make no claim.
3. **`find`/`split` on the staged path**: done — `macro.scala` consults `mayContainMatch`
   once before the loop instead of per position.
4. **A real literal search** for the longest required literal (Boyer–Moore–Horspool),
   instead of a per-character membership scan.

### `find`, not just `matches`

`PathologyBench` measures `matches`. `find` is the harder case for a budget: it tries every
start position, so a per-position budget of 20 000 steps can cost n × 20 000. `FindBudgetProbe`
measures it on `X.regex` (staged where possible, `runtimeEngine` otherwise), best of 3, at
n = 64…1024, against java:

```
                        absent literal          literal present
(?:a+)+b    oregano   0.08 -> 0.11 ms         14.3 -> 29.5 ms
            java      0.19 -> 14.4 ms         0.07 -> 25.9 ms
(a*)*b      oregano   0.02 -> 0.007 ms         0.12 -> 0.08 ms
            java      0.11 -> 26.9 ms         0.004 -> 0.003 ms
(a|a?)+c    oregano   0.001 -> 0.004 ms        0.18 -> 0.13 ms
            java      0.08 -> 0.33 ms         0.005 ms flat
```

Two readings, and the difference between them is the point of the whole exercise:

- **absent literal**: the prefilter decides alone, so the cost is one linear scan. At n=1024
  that is 0.11 ms against java's 14.4 ms on `(?:a+)+b` -- 130x, because java restarts its
  search at every position and Oregano does not have to. This is *the filter working*, not
  the engine being fast.
- **literal present**: the filter passes and the engine must search. `(?:a+)+b` then costs
  14 ms at n=64 and 29 ms at n=1024 -- bounded, but bounded by n x 20 000 steps rather than
  by anything clever, and java is the same shape of slow. `(a*)*b` and `(a|a?)+c` are flat
  in n, so the blow-up is specific to the nested-`+` shape.

So the honest summary is: `find` is linear when the filter can decide, and used to be
n × budget when it could not.

### The quadratic fallback is gone

`BacktrackVM.find` fell back to `linearFrom(start)`, which ran the **anchored** Pike VM once
per start position -- O(n²m). `RE2Machine` is a Pike VM, so unanchored search is one pass:
seed a start thread at every position, appended after the live threads so existing (higher
priority, lefter) starts win, and stop seeding once a match has been seen. That is java's
leftmost-first rule, and continuing to drain the queue afterwards is what lets a greedy
higher-priority thread extend a match to its longest form.

`runtimeEngine.findFirstIn` had the same shape and a worse cause: `CPSMatcher.findCaps`
restarts the matcher at every position, unbudgeted. It now tries one Pike VM pass with
captures first (`re2FindCaps`) and only falls back to CPS if the VM cannot lower the program.

The staged `findFirstIn` and `split` were the worst of the three: they walk positions calling
the prefix finder, which for a non-linear program delegates to CPS *per position*. Both now
delegate wholesale to `runtimeEngine` when `isLinearlySearchable` is false, the same rule
`matches` already used.

Measured on `(?:a+)+b` with the literal present (`FindPathProbe`, best of 3):

```
n=64     staged 14.55 -> 1.12 ms      runtimeEngine 0.82 ms     java 0.40 ms
n=256    staged 25.56 -> 0.95 ms      runtimeEngine 0.92 ms     java 1.01 ms
n=1024   staged 49.12 -> 1.37 ms      runtimeEngine 0.92 ms     java 30.10 ms
```

Flat in n, 22x faster than java at n=1024, with the full suite green -- including the capture
differentials and `RuntimeEngineFindProperties`, which is what makes the Pike VM's
leftmost-first seeding safe to claim.

## Compilation cost: `.` was materialised into a 65 536-element set

`ProgramCompiler.compileRegexp("(.*)*b")` took **20-28 ms** where `(?:a+)+b` took 0.3 ms, for a
nine-instruction program. The cost was not in the compiler: `Prefilter.analyse` turned every
`Pattern.Class` into a `Set[Int]` of its members before asking whether it was small enough, and `.`
is the whole BMP -- 65 536 insertions. `analyse` visits a sub-pattern up to three times (first run,
prefix run, suffix run), so a dot cost ~200 000 insertions per compile, and every `X.regex`
construction or `runtimeEngine` build paid it.

The class is now measured by counting ranges and bailing out past `FirstSetLimit`, which is O(ranges).
`PrefilterTests` pins the answers that must not change: `.`, `.*b` and `[^a]*b` make no
first-character claim, `ab` claims `a`, and `[a-z]*#` claims `a-z` plus `#` because the loop is
nullable.

```
compileRegexp("(.*)*b")   20-28 ms  ->  0.6 ms
first call on a staged class  57-71 ms  ->  0.9 ms
```
