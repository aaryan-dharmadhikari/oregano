# Branch summary: `staging/integration`

Merging nine unit branches (`u1`–`u9`), the verification work behind `docs/verification.md`,
and the performance/robustness pass that followed. State at the time of writing: **326 tests on the
JVM, 0 failed, 0 pending**; **127 green on Scala.js**; Native compiles and tests in CI; `formal/`
builds with no `sorry`; CI green on all five legs (JVM 11/17/21, JS, Native) under `-Werror`.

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
included), `CharClassProperties` (17 classes × every Latin-1 character), `CountingProperties`
(counted repetitions, degenerate bounds, captures), `ParserDifferential` (accepts and rejects what
java does), `FindCaptureDifferential` (the spans of a *find*, 179 comparisons),
`SplitDifferential` (434 comparisons over 0–4 character inputs), `AnchorParityTests`.

## Defects found and fixed

**Engines.** `RE2Machine` cut its thread queue on every `MATCH`, mid-input included, because
the guard was unbraced (`a|ab` on `"ab"` returned `false`); it was not exception-safe, so a
failed call poisoned the next; it reported `submatches = [0, -1]` — half a span — for a failed
match. `CPSMatcher.matches` never consulted the prefilter, only `find` did, so every rejected
input paid the full 20 000-step budget before the linear engine confirmed what the filter
already knew. `BacktrackVM.find` preferred the Pike VM whenever it did not *throw*, even when it
returned a wrong `false`, and its `BudgetExceeded` handler returned the verdict for the single
start position that blew the budget — so `((?:[bc]*)+)+\u0000{2}|\Z` on `"cccb"` stopped scanning
before position 4 and missed an empty match java finds.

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

## Performance work, in four layers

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

**Staging and compilation cost**, found by `docs/find-pathology.md` and the probes beside it:

- the generated `findFirstIn` spliced `Regex.runtimeEngine(pattern)` inside its lambda, so every
  call re-compiled the pattern to run a 0.09 ms search. A `lazy val rt` took `(.*)*b` from 28 ms
  to 0.32 ms;
- `Prefilter.analyse` materialised every character class into a `Set` *before* asking whether it
  was too big, and `.` is the whole BMP — 65 536 insertions, up to three times per analysis.
  Counting ranges first took `compileRegexp("(.*)*b")` from 20–28 ms to 0.6 ms;
- a `.` loop body is no longer staged: the staged search repeats one attempt per start position,
  and `.` consumes the terminator, so each attempt runs to the end. Class bodies are linear
  (`ClassLoopFindProbe`: growth 1.2–1.9 per doubling over `[a-z]*#`, `([a-z]*)*#`, `(a*)*b`,
  `(a|b)*c`), so the exclusion is deliberately narrow.

## A Lean 4 development (`formal/`)

No Mathlib: sufficiency of Theorem 1 (`cps_iff`, `positions_are_progression`), plus a
machine-checked necessity witness (`backoffs_incomplete`) and `fuel_cannot_help`.
`formal/README.md` states what is *not* proved — necessity in general, and Theorem 2.

## CI is the gate, and `java.util.regex` is not always an oracle

`CI=true` turns on `tlFatalWarnings`, so CI compiles with `-Werror` while local incremental builds
do not re-emit warnings; "326 tests pass" and "CI red" were both true for a while. Every leg is now
reproduced locally with a clean compile before a push, and CI has since found three defects and
four oracle divergences that local runs had not.

The oracle itself needed scoping, each case pinned rather than worked around:

- `\b` on a non-ASCII character changed its answer between temurin 11 and 21, so the `\b` corpus is
  ASCII and Oregano's RE2 semantics are pinned instead;
- java's capture spans can contradict themselves (a child span left over from an abandoned
  repetition iteration while its parent is unset), so spans are compared only where java is
  self-consistent, and groups inside a repetition are not compared at all;
- Scala.js and Scala Native ship *ports* of `java.util.regex` that disagree with OpenJDK on
  `(a*)*b`, so the java-oracle suites are JVM-only;
- java hoists a `Begin` out of a quantified group, so `(\A|z){2}` on `"z"` matches here and in
  Python but not in java. All three answers are asserted.

## Documented divergences, each pinned with both sides asserted

Java's leak on nested captures (four witnesses), the zero-width span Oregano keeps where java
unsets, priority order under a counted repetition over a nullable body, and the port differences
above.

## What it does not do

- **Lazy quantifiers are not implemented.** `a*?`, `a+?`, `a??`, `a{2,3}?` are java 8+ syntax;
  Oregano's parser rejects the `?` after a quantifier. `docs/lazy-quantifiers.md` scopes the work
  file by file — the AST flag, `LOOP_LAZY` rather than swapped operands, the ordering rule for each
  engine, why `isLinearlySearchable` must refuse it (Backoffs is a greedy argument), and the four
  suites to write first. Two the other way: `a**` and `[a-\d]` are accepted where java rejects them.
- No ReDoS *immunity*: the backtracking engines are exponential by construction. The claim is
  that the budget bounds the damage, not that the search is linear. `CPSMatcher` on nested
  counted repetition with the literal present still grows until its budget bites.
- No offset parity *in general*: parity is over the generated domain; the divergences above are
  outside it.
- No Unicode coverage: the generator is ASCII, and case folding is still TODO in
  `Inst.matchRune`. Code-unit vs code-point behaviour is documented, not fixed.
- Capture queries are budgeted except for one structural case: a program containing a
  zero-width assertion cannot be handed to the Pike VM (`EMPTY_WIDTH` is not lowerable), so
  `matchesWithCaps` runs the CPS matcher with no budget. Measured (`CapsBudgetProbe`): ordinary
  adversarial patterns stay under 2 ms flat at n = 16…32, and the one assertion witness tried —
  `(\b|a{0,3})+b` — is flat to n=96 as well. A hole in the argument, not an observed blow-up.
- There is no `split(CharSequence, Int)`, so java's limit rules above 0 are unobservable here.
- No unexplained boundaries left: an earlier note claimed `(a|b)*c` overflowed at ~1M
  characters; that was a probe building its *pattern* from the input, so java compiled a
  million-character pattern. The staged matcher takes a 1 048 577-character input in 49 ms.

## Verifying it

```bash
# JDK 21 and sbt on PATH, -Xmx1200m for the test JVM
CI=true sbt oregano/test       # 326 tests; CI=true is what turns on -Werror
CI=true sbt oreganoJS/test     # 127 tests; the java-oracle suites are JVM-only by design
CI=true sbt "oreganoNative/Test/compile"   # no clang locally; CI runs the suite
sbt "benchmark/runMain oregano.bench.PathologyBench"    # the pathology report
sbt "benchmark/runMain oregano.internal.FindPathologyBench"
sbt "benchmark/runMain oregano.internal.ClassLoopFindProbe"
cd formal && lake build        # Lean, no Mathlib needed; needs elan on PATH
```

`docs/verification.md` is the claim-by-claim version of this, written so that every statement
names the check that fails when it stops being true; §7 says what is not covered and §10 what is
left.
