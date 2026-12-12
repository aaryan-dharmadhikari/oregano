# Branch summary: `staging/integration`

Merging nine unit branches (`u1`–`u9`), the verification work behind `docs/verification.md`,
and a later performance/robustness pass. State at the time of writing: **317 tests, 0 failed,
0 pending**; **126 tests green on Scala.js**; `formal/` builds with no `sorry`.

## Verification: the invariant suites

Each tied to a claim in `docs/verification.md`:

| suite | claim |
|---|---|
| `EngineAgreementProperties` | the four engines agree with each other and with `java.util.regex` |
| `CaptureSanityProperties` | capture spans are well formed, laminar, and identical to java's outside the documented divergences |
| `DeterminismProperties` | the same input gives the same answer, and a failed call leaves no state |
| `LinearScalingProperties` | the linear engine's *work* doubles with the input, measured in queue visits |
| `BackoffsCompletenessProperties` | Theorem 1's boundary, exhaustively over 18 families |

Differential suites, all against `java.util.regex` as the oracle: `RuntimeEngineTests` (the
public API), `StagedApiTests` + `StagedApiProperties` (split / find / unapplySeq, fixed table
and random inputs), `RuntimeEngineFindProperties` (which match is reported, leftmost-first
included), `CharClassProperties` (17 classes × every Latin-1 character), `ParserDifferential`
(accepts and rejects what java does).

## Defects found and fixed

**Engines.** `RE2Machine` cut its thread queue on every `MATCH`, mid-input included, because
the guard was unbraced (`a|ab` on `"ab"` returned `false`); it was not exception-safe, so a
failed call poisoned the next; it reported `submatches = [0, -1]` — half a span — for a failed
match. `CPSMatcher.matches` never consulted the prefilter, only `find` did, so every rejected
input paid the full 20 000-step budget before the linear engine confirmed what the filter
already knew.

**The staged path.** `(a?){12}b` could not be staged at all (`Unsupported op: NOP`), and once
`NOP` was handled the generator exhausted the compiler heap, so it now has a size budget and
falls back to the runtime matcher. `(a|b)*c` took a *recursive* loop, one frame per iteration,
and overflowed on long inputs — although a single-rune alternation is fixed width and
unambiguous, i.e. exactly the Backoffs soundness condition. The inlined backtracker had no step
budget at all, so `"(?:a+)+b".regex` was exponential.

**The generated API.** `findFirstIn`/`split` returned nothing on the empty input (`while (pos <
len)`); `split` ignored java's rules about the leading empty piece and trailing empties;
`unapplySeq` both kept group 0 (a Scala extractor drops it) and *dropped* unmatched groups
instead of reporting `null`, which breaks `case r(x, y)` on `(a)|(b)`.

**The parser.** A backslash could not escape a metacharacter at all: `"\*".regex`,
`"\]".regex`, `"\{".regex`, `"\$".regex` and `"[\]]".regex` all failed to parse while java
accepts them. A backslash before a non-alphanumeric is now that literal character.

## Performance work, in three layers

**Prefilters** (`docs/prefilters.md`): necessary conditions computed once from the compiled
pattern — minimum length, literal prefix/suffix, required characters, java's `First` character
set — checked before any engine runs. `(?:a+)+b` on `"a"*24` went from 1,574 ms to 1.6 ms in
`CPSMatcher` and 541 ms to 0.39 ms in `BacktrackVM`.

**Budgeted hand-off**: the backtrackers run under a step budget of `8 × n × program` and, when
it is exhausted, finish on `RE2Machine`. Captures survive because the Pike VM already threads a
capture array per thread. `docs/pathology-report.md` is the bench that found the cases where
this matters, and it lists the five things the bench itself got wrong before it got anything
right.

**Unanchored search**: `find` used to restart the anchored machine at every position, O(n²m),
in three places. `RE2Machine` is a Pike VM, so unanchored search is the same step loop with a
start thread seeded per position; `BacktrackVM.find`, `runtimeEngine.findFirstIn` and the staged
`findFirstIn`/`split` now all reach it. `(?:a+)+b` with the literal present went from 49 ms to
1.37 ms at n=1024, flat, against java's 30 ms.

## A Lean 4 development (`formal/`)

No Mathlib: sufficiency of Theorem 1 (`cps_iff`, `positions_are_progression`), plus a
machine-checked necessity witness (`backoffs_incomplete`) and `fuel_cannot_help`.
`formal/README.md` states what is *not* proved — necessity in general, and Theorem 2.

## Documented divergences, each pinned with both sides asserted

Java's leak on nested captures (three witnesses), the zero-width span Oregano keeps where java
unsets, priority order under a counted repetition over a nullable body, and the JS regex port's
group-in-repetition difference (which is why five java-oracle suites are JVM-only).

## What it does not do

- **Lazy quantifiers are not implemented.** `a*?`, `a+?`, `a??`, `a{2,3}?` are java 8+ syntax;
  Oregano's parser rejects the `?` after a quantifier. Laziness changes the order in which the
  backtracker and the Pike VM try alternatives — a different exploration, not a patch — so it
  is pinned in `ParserDifferential` as a gap rather than half-done. Two the other way: `a**`
  and `[a-\d]` are accepted where java rejects them.
- No ReDoS *immunity*: the backtracking engines are exponential by construction. The claim is
  that the budget bounds the damage, not that the search is linear. `CPSMatcher` on nested
  counted repetition with the literal present still grows until its budget bites.
- No offset parity *in general*: parity is over the generated domain; the divergences above are
  outside it.
- No Unicode coverage: the generator is ASCII, and case folding is still TODO in
  `Inst.matchRune`. Code-unit vs code-point behaviour is documented, not fixed.
- No Scala Native run: no clang on the build box.
- Capture queries are budgeted except for one structural case: a program containing a
  zero-width assertion cannot be handed to the Pike VM (`EMPTY_WIDTH` is not lowerable), so
  `matchesWithCaps` runs the CPS matcher with no budget. Measured (`CapsBudgetProbe`):
  ordinary adversarial patterns stay under 2 ms flat at n = 16…32, and the one assertion
  witness tried — `(\b|a{0,3})+b` — is flat to n=96 as well. A hole in the argument, not an
  observed blow-up.
- No unexplained boundaries left: an earlier note claimed `(a|b)*c` overflowed at ~1M
  characters; that was a probe building its *pattern* from the input, so java compiled a
  million-character pattern. The staged matcher takes a 1 048 577-character input in 49 ms.

## Verifying it

```bash
sbt oregano/test        # 317 tests
sbt oreganoJS/test      # 126 tests; the java-oracle suites are JVM-only by design
sbt "benchmark/runMain oregano.bench.PathologyBench"   # the pathology report
cd formal && lake build # Lean, no Mathlib needed; needs elan on PATH
```

`docs/verification.md` is the claim-by-claim version of this, written so that every statement
names the check that fails when it stops being true, and §7 says what is not covered.
