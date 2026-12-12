# Branch summary: `staging/integration`

Everything below is on one branch, merging nine unit branches (`u1`–`u9`), the verification
work behind `docs/verification.md`, and a later performance/robustness pass. State at the
time of writing: **309 tests, 0 failed, 0 pending**; **126 tests green on Scala.js**;
`formal/` builds with no `sorry`.

## Verification: five invariant suites

Each tied to a claim in `docs/verification.md`:

| suite | claim |
|---|---|
| `EngineAgreementProperties` | the four engines agree with each other and with `java.util.regex` |
| `CaptureSanityProperties` | capture spans are well formed, laminar, and identical to java's outside three documented divergences |
| `DeterminismProperties` | the same input gives the same answer, and a failed call leaves no state |
| `LinearScalingProperties` | the linear engine's *work* doubles with the input, measured in queue visits |
| `BackoffsCompletenessProperties` | Theorem 1's boundary, exhaustively over 18 families |

## Nine engine defects, all fixed at the root rather than pinned

1. `RE2Machine` cut its thread queue on every `MATCH`, mid-input matches included, because
   the accepted-match guard was unbraced. `a|ab` on `"ab"` returned `false`.
2. `RE2Machine` was not exception-safe: a `bad inst` throw left the queue populated, so the
   next call skipped the assertion and answered `false`.
3. `RE2Machine` reported `submatches = [0, -1]` for a failed match — half a span.
4. `findFirstIn` / `split` on the empty input returned nothing, because the macro generated
   `while (pos < len)`.
5. Lazy quantifiers (`a+?`) were silently parsed as greedy `(a+)?`, widening the language.
6. `\Qab\E?` let the quantifier bind to the whole quote instead of the last character.
7. Counted repetition could not be staged at all: `(a?){12}b` failed to compile with
   `Unsupported op: NOP`, and once `NOP` was handled the code generator exhausted the
   compiler heap. It now has a size budget and falls back to the runtime matcher.
8. `(a|b)*c` took a recursive loop — one stack frame per iteration — and overflowed on long
   inputs, although a single-rune alternation is fixed width and unambiguous, i.e. sound for
   Backoffs. It takes the iterative path now.
9. The staged matcher inlined the backtracker with **no step budget at all**, so
   `"(?:a+)+b".regex` was exponential in input length. It now refuses to stage a search
   that can blow up and delegates to a bounded runtime matcher.

## Performance work, in two layers

**Prefilters** (`Prefilter.scala`, `docs/prefilters.md`): necessary conditions computed once
from the compiled pattern — minimum length, literal prefix/suffix, required characters, and
java's `First` character set — checked before any engine runs. `(?:a+)+b` on `"a"*24` went
from 1,574 ms to 1.6 ms in `CPSMatcher` and 541 ms to 0.39 ms in `BacktrackVM`.

**Budgeted hand-off**: the backtrackers run under a step budget of `8 × n × program` and,
when it is exhausted, finish on `RE2Machine`. Captures survive the hand-off because the Pike
VM already threads a capture array per thread. `docs/pathology-report.md` is the bench that
found the cases where this matters.

## A Lean 4 development (`formal/`)

No Mathlib: sufficiency of Theorem 1 (`cps_iff`, `positions_are_progression`), plus a
machine-checked necessity witness (`backoffs_incomplete`) and `fuel_cannot_help`.
`formal/README.md` states what is *not* proved — necessity in general, and Theorem 2.

## Documented divergences, each pinned with both sides asserted

Java's leak on nested captures (three witnesses), the zero-width span Oregano keeps where
java unsets, and priority order under a counted repetition over a nullable body.

## What it does not do

- No ReDoS *immunity*: the backtracking engines are exponential by construction. The claim
  is that the budget bounds the damage, not that the search is linear.
- No offset parity *in general*: parity is over the generated domain; the three divergences
  above are outside it.
- No Unicode coverage: the generator is ASCII, and case folding is still TODO in
  `Inst.matchRune`. Code-unit vs code-point behaviour is documented, not fixed.
- No Scala Native run: no clang on the build box.
- Capture queries are budgeted except for one structural case: a program containing a
  zero-width assertion cannot be handed to the Pike VM (`EMPTY_WIDTH` is not lowerable), so
  `matchesWithCaps` runs the CPS matcher with no budget. Measured (`CapsBudgetProbe`):
  ordinary adversarial patterns stay under 2 ms flat at n = 16…32, and the one assertion
  witness tried — `(\b|a{0,3})+b` — is flat to n=96 as well, so the case is a hole in the
  argument rather than an observed blow-up.
- No unexplained boundaries left: an earlier note claimed `(a|b)*c` overflowed at ~1M
  characters; that was a probe building its *pattern* from the input, so java compiled a
  million-character pattern. The staged matcher takes a 1 048 577-character input in 49 ms.

## Verifying it

```bash
sbt oregano/test        # 309 tests, ~10 s
sbt oreganoJS/test      # 126 tests; the java-oracle suites are JVM-only by design
sbt "benchmark/runMain oregano.bench.PathologyBench"   # the pathology report
cd formal && lake build # Lean, no Mathlib needed; needs elan on PATH
```

`docs/verification.md` is the claim-by-claim version of this, written so that every
statement names the check that fails when it stops being true, and §7 says what is not
covered.
