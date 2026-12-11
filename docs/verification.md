# Verification: the engine's design constraints as executable checks

This document is the *claim* the project makes about its engines, written so that
each claim is paired with the check that fails the build when it stops being
true. It is deliberately narrow: it says what is verified, over exactly which
domain, and — with equal weight — what is **not** verified.

Everything here is enforced by five ScalaTest/ScalaCheck suites:

```
oregano/testOnly \
  oregano.internal.EngineAgreementProperties \
  oregano.internal.CaptureSanityProperties \
  oregano.internal.DeterminismProperties \
  oregano.internal.LinearScalingProperties \
  oregano.internal.BackoffsCompletenessProperties
```

Two suites are JVM-only because they use `java.util.regex` as an oracle
(`EngineAgreementProperties`) or measure wall-clock time
(`LinearScalingProperties`); the other three carry no platform dependency and
live in `oregano/shared/src/test`, so they run on the JVM, Scala.js and Scala
Native builds. The shared generator lives in
`oregano/shared/src/test/scala/oregano/internal/InvariantGenerators.scala`.

## Conventions used throughout

- **Full match only.** "Matches" always means *anchored at both ends*, i.e.
  `java.util.regex.Matcher.matches`, `CPSMatcher.matches`, `BacktrackVM.matches`
  and `RE2Machine.matches` with `anchorEnd = true`. Prefix/`find` semantics are
  exercised elsewhere (`CPSMatcher.find`, `genPrefixFinderPattern`) and are
  outside these invariants.
- **Slot layout.** A capture array is `[start_0, end_0, start_1, end_1, …]` with
  `-1` for a group that did not participate, exactly as in
  `docs/capture-semantics.md`.
- **Group-count convention (measured, not assumed).**
  `PatternResult.groupCount` is `PatternBuilder.nextGroup`, which starts at `1`
  (the slot reserved for the whole match) and is bumped once per capturing `(`.
  It therefore counts group 0, i.e.

  ```
  PatternResult.groupCount == java.util.regex.Matcher.groupCount + 1
  array length             == 2 * PatternResult.groupCount
                           == 2 * (javaGroupCount + 1)
  ```

  `CaptureSanityProperties` asserts this identity directly.
- **Bounded depth, not proof.** Each check quantifies over either a sampled or a
  finite enumerated domain. A green run is a refutation of "this invariant is
  already broken on a case of this shape"; it is not a proof of the invariant for
  all inputs. Where the underlying result *is* a theorem (invariant 5), the
  theorem is the proof and the suite is its executable shadow.

## 1. Engine agreement

**Statement.** Over the supported pattern subset, the two backtracking engines and
the external oracle agree:

```
BacktrackVM.matches(prog, s)
  == CPSMatcher.matches(pattern, ncap, s)
  == java.util.regex.Pattern.matches(re, s)          for every (re, s)
```

and the linear engine agrees with them on the sub-domain free of the defect in
§1.1:

```
RE2Machine(prog).matches(s) == java.util.regex.Pattern.matches(re, s)   (no `|` in re)
```

The full four-engine statement — including `|` — is **violated** by `RE2Machine`;
see §1.1. It is kept as an executable `pendingUntilFixed` check rather than
deleted, so it turns red the moment anyone "fixes" the suite without fixing the
engine, and turns red again (as a reminder to un-pend it) once the engine is fixed.

**Check.** `EngineAgreementProperties` (`oregano/jvm/src/test`), five checks:

1. **Green.** 300 generated `(re, s)` cases: `BacktrackVM` and `CPSMatcher` versus
   java. Engines that *throw* are reported as a distinct outcome
   (`Left("… threw …")`) rather than silently skipped, and the property
   self-checks for **non-vacuity** (the sample must contain both accepting and
   rejecting cases, or "all agree" would be trivially satisfiable by a generator
   that only produces non-matches).
2. **Green.** The same two engines on a fixed list of 8 long inputs (60–300 characters)
   over fixed-width and one-level loops, where the search stays polynomial. These are
   the only cases long enough to exercise the Backoffs `(width, count)` arithmetic over
   dozens of iterations and the exit continuation at every prefix of the run.
   `RE2Machine` joins on the alternation-free cases. A *generated* wide-input ladder was
   tried first and removed: random patterns such as `((a*)*)*b` make the backtracking
   engines — and `java.util.regex` itself — exponential, so it hung for over twelve
   minutes of CPU. Measured on this box, `BacktrackVM` on `((a*)*)*b` costs 10 ms at
   n = 8, 90 ms at n = 10, 486 ms at n = 14 and 1.4 s at n = 15 — roughly ×3 per extra
   character, so a 16-character draw is already seconds and one more nesting level is
   minutes. Deep-iteration coverage instead comes from invariant 5, which
   enumerates every string up to length 8 for its 14 families.
3. **Green.** `RE2Machine` versus java over 300 generated alternation-free cases —
   the linear engine's verified sub-domain, and an explicit statement that the
   defect is *specific* to the discarded-alternative mechanism rather than a
   general unsoundness of the simulation.
4. **`pendingUntilFixed`.** The minimal counterexample `a|ab` on `"ab"`.
5. **`pendingUntilFixed`.** `RE2Machine` versus java over the whole generated
   domain, including `|`.

Why this is not a tautology: the three engines share only the Prog IR (and
`CPSMatcher` does not even share that — it walks `Pattern` directly). They use
three unrelated control structures (an explicit choice-point stack, staged
continuations, a Pike/Thompson thread list), so agreement pins down the lowering,
the greedy/leftmost-first precedence rules and the anchoring convention at once.

**Domain.** Patterns: literals over `{a, b, c}`, `[…]` classes of those
characters, `|`, concatenation, `*`, `+`, capturing `(…)` and non-capturing
`(?:…)`, nesting depth ≤ 2, length ≤ 30. Inputs: ≤ 6 characters over `{a, b, c}`
for the sampled properties, plus the 8 fixed long inputs above. 300 cases per
property.

**Exclusions.** `?`, `{n,m}` and lazy quantifiers are outside the domain because
the parser (`parser.scala`) has no postfix production for them; `^`, `$`, `\b`,
lookaround, backreferences and named groups likewise have no production, so they
cannot reach an engine through the string API at all. `.` and the predefined
classes (`\d \w \s` and negations) *are* supported but are **not** generated, so
agreement on them is not established here (they are covered piecemeal by
`RuntimeLinearMatcherTests_*` and `RegexPropertyTests`). Character classes with
ranges, negation or `&&` intersection are supported but also not generated.
Capture values are not compared in this suite (only verdicts) — see invariant 2.

### 1.1 Known violation: `RE2Machine` discards lower-priority alternatives

**Invariant violated.** `RE2Machine` is **not** a correct anchored full-match
engine: it returns `false` where every other engine — and `java.util.regex` —
returns `true`.

**Minimal counterexample.**

```
RE2Machine("a|ab") on "ab"  ==  false        java / BacktrackVM / CPSMatcher == true
```

**Mechanism.** `RE2Machine.step` treats reaching `InstOp.MATCH` as terminal for
the whole thread list: on a `MATCH` thread it records/checks the match and then
calls `free(runq, j + 1)`, clearing every lower-priority thread from the current
queue. That cut is only sound at end-of-input — with `anchorEnd = true`, a `MATCH`
reached before EOF is *not* an accepted match, and the lower-priority threads it
kills may be the only ones that could consume the remaining input and reach EOF.
For `a|ab` on `"ab"`: the left alternative reaches `MATCH` at position 1, the cut
fires, and the right alternative (still at `RUNE1 'b'`) is dropped, so the input
is never fully consumed and `matchcap(1)` stays `-1`.

**The guard in the source does not actually cover the cut.** The four statements
after `if (anchorEnd && rune == -1 || !anchorEnd) then` are indented at the *same*
column as the `if` (24 spaces, `RE2Machine.scala:174-178`), so the `then` body is
the run of statements up to `matchedHere = true` and `free(runq, j + 1)` falls
outside it, executing on every `MATCH` thread. This is observable, not inferred:
at a mid-input `MATCH` the queue is emptied while `matchcap(1)` stays `-1` (cut
fired, match not recorded), and at EOF `matchcap` *is* written (the recording part
of the body ran). Any fix must therefore brace the guard around all four
statements — adding a `rune == -1` condition to the existing `if` alone changes
nothing.
The same shape appears with
`[c]|[abc]*` on `"ca"` and `a[b]|abc` on `"abc"`.

Observed distribution over the generator (500 sampled cases): 3 of 139 cases
containing `|` mismatched, 0 of 361 alternation-free cases did — all three were
false negatives (`re2=false`, `java=true`); no false positives were observed. So
in this domain the defect needs an alternation whose left branch can complete the
whole pattern on a *proper prefix* of an input the right branch matches fully.

The precise trigger is structural rather than syntactic: the cut fires when a
`MATCH` thread is popped at a non-final position while live lower-priority threads
remain behind it in the same queue. An alternation is the only construct in the
current grammar that can place the pattern's `MATCH` *ahead of* a still-runnable
thread — every other construct expands `MATCH` last, because a greedy loop appends
its exit after its body. That argument, plus the measured distribution above, is
what makes the alternation-free sub-domain in §1b a defensible boundary; it is
still a boundary, not a proof, since a shape outside the generator could break it.

**Scope and status.** `RE2Machine` is only used by the benchmarks and the
`RuntimeLinearMatcherTests_*` suite (fixed patterns whose `MATCH` is reachable
only at EOF), so nothing in the production `Regex` path depends on it — but the
"linear engine agrees with the others" claim is false as stated until this is
fixed. The fix is local: in `RE2Machine.step`, gate the queue cut (and the
`matchcap` write) on the accepted-match condition `rune == -1` rather than on
reaching `MATCH`. It is **not** applied here: this unit is tests and documentation
only. The two `pendingUntilFixed` checks in `EngineAgreementProperties` carry the
counterexample; removing the `pendingUntilFixed` call once the engine is fixed
turns them into enforcement.

## 2. Capture-span sanity

**Statement.** Every capture array returned by `CPSMatcher.matchesWithCaps` for a
full match is a well-formed set of spans:

1. `arr.length == 2 * PatternResult.groupCount` (= `2 * (javaGroupCount + 1)`);
2. spans are reported **iff** the boolean verdict is a match;
3. group 0 is exactly `(0, s.length)`;
4. every slot pair is either unset (`-1, -1`) or a valid span with
   `-1 <= start <= end <= s.length`; a slot is never half-set (`-1` for one end
   and not the other);
5. the set of set spans is **laminar**: any two spans are nested or disjoint.

**Check.** `CaptureSanityProperties` (`oregano/shared/src/test`), 300 generated
cases; (1)–(4) in one property, (5) in a second.

Clause (5) is worth stating explicitly rather than treating as a nicety: a
capture is written between its own entry and exit, so a correct rollback makes
the winning match's spans laminar. The one well-known regex engine behaviour that
violates it is Java/PCRE's *capture leak on quantifier backtracking*
(`docs/capture-semantics.md`), which Oregano deliberately does not copy. Clause
(5) is therefore the executable form of that design decision, and it would flag
any future "bug-for-bug compatibility" patch that reintroduced the leak.

**Domain.** As invariant 1 (same generator, including patterns where a capturing
group sits inside a quantified subexpression — the region where Java's leak
lives and where Oregano's rollback is load-bearing).

**Exclusions.** Spans are **not** compared against `java.util.regex` here: inside
a quantified capturing group the offsets legitimately differ (the leak). Java
parity for captures is asserted text-wise by `RegexPropertyTests`
(`genCaptureSafeRegex`) and offset-wise on wart-free fixed patterns by
`StagedProgCaptureDifferentialTests`. `BacktrackVM` has no capture support at all
(boolean only), so it contributes nothing here. The linear engine's
`matchcap`/`submatches` are not checked for span sanity or parity — only its
verdict is (invariants 1 and 4). Captures from `Regex`'s public
`matchesWithCaps` path (staged) are covered only indirectly, via invariant 5's
staged-Prog-vs-staged-CPS slot comparison.

## 3. Determinism

**Statement.** Matching is a pure function of (pattern, input): repeating a match
— with freshly compiled artefacts or on a reused engine instance — yields the
identical verdict and identical capture slots.

**Check.** `DeterminismProperties` (`oregano/shared/src/test`), 200 generated
cases, three properties:

1. `observe(re, s)` twice, each time re-parsing, re-building the `Prog` and
   building a fresh `RE2Machine`; the two `Observation`s must be equal.
2. The same `Pattern`, `Prog` and `RE2Machine` instance called three times;
   calls 2 and 3 must equal call 1.
3. One `RE2Machine` instance reused across the whole enumerated input space
   (`{a,b,c}^≤4`, 121 inputs, in a fixed order) versus a freshly built machine per
   input, then a second sweep in the same order. Properties 1–2 catch a missing
   reset for a *repeated* input; property 3 catches state that survives a call
   and is then fed a *different* input — the failure mode a random sampler is
   worst at finding.

This is the suite aimed at `RE2Machine`, which owns mutable state (`q0`/`q1`
queues, a thread pool, `matchcap`). `BacktrackVM` and `CPSMatcher` allocate their
state per call, so for them the property is a cheap regression guard.

**Domain.** As invariant 1.

**Exclusions.** Determinism is per-JVM, single-threaded. Thread-safety is **not**
claimed and not tested: runtime staging (`scala.quoted.staging`) is documented as
not thread-safe, and `RE2Machine` instances are mutable by design (one machine is
not safe to share between threads — the check only says a machine is reusable
*sequentially*). Cross-JVM/backend reproducibility (same verdicts on JVM vs
Scala.js vs Native) is not compared by this suite either; the shared suites
happening to run on all three is not the same as a cross-backend differential.

## 4. Linear scaling on pathological patterns

**Statement.** For the canonical catastrophic-backtracking shapes, the
Pike/Thompson engine runs in time linear in the input length:

```
t(2n) <= 8 · t(n)      and      t(n) <= 2 s       for n ∈ {1000, 2000, 4000}
```

**Check.** `LinearScalingProperties` (`oregano/jvm/src/test`). Patterns
`(a*)*b`, `(a|aa)*c`, `(a+)+b`, `(a|a)*b` on `"a" * n`. Each case first asserts
the verdict (`false` — every one of these shapes has no trailing `b`/`c`, so the
answer is derived from the pattern, not from Java: Java itself does not finish
`(a+)+b` on these lengths), then warms up with 5 untimed matches (JIT + thread
pool growth), then takes the **median of 3** timed matches. Both the doubling
bound and the hard 2 s ceiling are asserted per case, and every measurement is
printed so the numbers are auditable from the test log rather than only via the
pass/fail bit.

The 8× band is four times the ~2× growth a linear simulation shows (per-position
work is bounded by `prog.numInst`). It is deliberately loose enough to survive a
noisy shared machine and still tight enough that super-linearity cannot hide: an
engine whose per-position cost grows with `n` (the ReDoS failure mode) exceeds it
by orders of magnitude, not by a few percent. **The bound is not to be relaxed to
make the suite green** — a violation by a wide margin is a real finding about the
engine, not about the machine.

**Domain.** Four patterns × three lengths, on the build box, single-threaded,
`taskset`-pinned to one core.

**Exclusions.** This does **not** claim anything about the backtracking engines:
`BacktrackVM`, `CPSMatcher` and the staged Prog matcher are exponential on exactly
these patterns, by construction (Theorem 2, `docs/backoffs-completeness.md`), and
are not measured. Oregano therefore makes **no ReDoS-resistance claim** in
general — only "the linear engine, when used, is linear". Allocation, constant
factors and the Prog-vs-CPS throughput ratios are out of scope (JMH suites under
`benchmark/`). Wall-clock figures are machine-specific: the ratios are the claim,
the microseconds are not. The patterns are all "ambiguous nested quantifier"
shapes; no claim is made about linearity for pathological *programs* (huge
`prog.numInst`), huge alphabets or non-ASCII input.

## 5. Backoffs completeness (Theorem 1)

**Statement.** Let `bodyNeedsRecursivePath` route a `LOOP` to the allocation-free
Backoffs fast-path iff its body is fixed-width and unambiguous, and to the
recursive continuation path otherwise. Then inside the completeness regime the
Backoffs-optimised Prog matcher agrees with the CPS substrate, and off it the
recursive path does:

```
stagedProg(re)(s) == stagedCPS(re)(s)        for every s over re's alphabet
stagedProgWithCaps(re)(s) == stagedCPSWithCaps(re)(s)     (same, on slots)
```

**Check.** `BackoffsCompletenessProperties` (`oregano/shared/src/test`). Fourteen
pattern families from the repo's own corpus, each enumerated **exhaustively**
over its alphabet (`InvariantGenerators.allStrings`), not sampled: 10,969 strings
in total, run twice (boolean sweep and capture-slot sweep). Per family the suite
also asserts non-vacuity (both verdicts occur) and, separately, pins the two
Theorem 1 witnesses to `true`:

- `(a|ab)*c` on `"abc"` — greedy `forward` takes `a` ⟹ chain `{0,1}`; the match
  needs the continuation `c` at position 2, on the chain `{0,2}` the greedy pass
  never recorded;
- `(b*)*bc` on `"bbc"` — greedy eats `bb` (width 2) ⟹ chain `{2,0}`; the match
  needs position 1, off it.

| family | alphabet | max length | strings | side of the boundary |
|---|---|---:|---:|---|
| `(ab)*c` | `abc` | 6 | 1093 | Backoffs (fixed-width) |
| `(?:ab)*c` | `abc` | 6 | 1093 | Backoffs (fixed-width, non-capturing) |
| `(ab)+c` | `abc` | 6 | 1093 | Backoffs (fixed-width) |
| `(abc)*d` | `abcd` | 5 | 1365 | Backoffs (fixed-width) |
| `a*b` | `ab` | 8 | 511 | Backoffs (single rune) |
| `(a|b)*c` | `abc` | 6 | 1093 | recursive (any ALT) |
| `(a|a)*b` | `ab` | 8 | 511 | recursive (ambiguous ALT) |
| `(a|ab)*c` | `abc` | 6 | 1093 | recursive (unequal widths) — witness 1 |
| `(a|aa)*c` | `abc` | 6 | 1093 | recursive (unequal widths) |
| `(b*)*bc` | `bc` | 6 | 127 | recursive (nested loop) — witness 2 |
| `(a*)*b` | `ab` | 8 | 511 | recursive (nested nullable loop) |
| `(a+)+b` | `ab` | 8 | 511 | recursive (nested loop) |
| `((a|aa)*)b` | `ab` | 8 | 511 | recursive (nested, ambiguous) |
| `((a*)b*)bc` | `abc` | 5 | 364 | mixed (sequential loops) |

**Domain.** The fourteen families above, every string over the stated alphabet up
to the stated length. The staged matchers require string *literals*, so the
family list is fixed at compile time — this is the one invariant whose domain
cannot be extended by a generator.

**Exclusions.** Bounded string length: a missing chain that only appears at
length ≥ 7 (or beyond a family's alphabet) is not detected — the exhaustive
sweep is a refutation test, and Theorem 1 is the proof it shadows. Only
`BacktrackingProgMatcher` (staged Prog) is compared to `CPSMatcher` (staged CPS);
`BacktrackVM` is a third implementation over the same IR but is not compared here
(it is, in invariant 1). No capture comparison against `java.util.regex` — both
engines are Oregano engines, so they share the deliberate divergence from Java's
leak. Non-greedy `*?`/`+?`, bounded repetition, atomic/possessive groups (Avenue C
in `docs/backoffs-completeness.md`) and the widened-regime avenues A/B are future
work, not covered: they do not exist in the current router or parser. Nothing
here measures performance — "Backoffs is complete on this regime" is a
correctness claim; "Backoffs is faster than CPS" is a separate, benchmarked one.

## 6. Results

Run on one core (`taskset -c 0`), JDK 21, `-Xmx1200m`; the five suites together
take ~6–8 s of test time (12 tests, 0 failures, 2 pending). "pending" =
`pendingUntilFixed`, i.e. the check currently
fails and is expected to (it becomes a failure the moment it stops failing).

| # | invariant | suite | cases | result |
|---|---|---|---:|---|
| 1a | `BacktrackVM` = `CPSMatcher` = java on full match | `EngineAgreementProperties` | 300 + 8 long | **pass** |
| 1b | `RE2Machine` = java, alternation-free patterns | `EngineAgreementProperties` | 300 (+ long subset) | **pass** |
| 1c | `RE2Machine` = java, full domain incl. `\|` | `EngineAgreementProperties` | 300 + minimal case | **VIOLATED** (§1.1); 2 pending checks |
| 2 | capture-span sanity, incl. laminarity | `CaptureSanityProperties` | 300 × 2 | **pass** |
| 3 | determinism (fresh + reused artefacts) | `DeterminismProperties` | 200 × 2, 200×121, 200×121 | **pass** |
| 4 | linear scaling, `t(2n) ≤ 8·t(n)`, ≤ 2 s | `LinearScalingProperties` | 4 patterns × 3 lengths | **pass** |
| 5 | Backoffs completeness (Thm 1) | `BackoffsCompletenessProperties` | 10,969 × 2 sweeps | **pass** |

Invariant 4, measured (median of 3 after warm-up, µs per match; ratios ≈ 2 per
doubling, against a bound of 8):

| pattern | n = 1000 | n = 2000 | n = 4000 | t(2000)/t(1000) | t(4000)/t(2000) |
|---|---:|---:|---:|---:|---:|
| `(a*)*b` | 71.0 | 139.4 | 275.3 | 1.96 | 1.98 |
| `(a\|aa)*c` | 109.1 | 209.6 | 440.0 | 1.92 | 2.10 |
| `(a+)+b` | 118.6 | 260.2 | 484.9 | 2.19 | 1.86 |
| `(a\|a)*b` | 94.9 | 189.1 | 389.1 | 1.99 | 2.06 |

Invariant 5 was green on the first run for all 14 families, both sweeps (boolean
and capture slots) — including the five families whose bodies the router sends
down the Backoffs fast-path (`(ab)*c`, `(?:ab)*c`, `(ab)+c`, `(abc)*d`, `a*b`) and
the nine it sends down the recursive path.

**These numbers are not reproducible on demand, and the table above should not be
quoted as a speed.** The build box runs one `taskset -c 0` job at a time but other
processes share that core, so a second recorded run of the same suite produced
`(a*)*b` 501.9 / 997.2 / 4971.1 µs and `(a+)+b` 3373.9 / 1324.9 / 5597.2 µs — the
`n = 1000` figure *larger* than `n = 2000` for the latter, i.e. dominated by
scheduling noise rather than by the engine. Both runs pass the bound (`t(4000) ≤
8·t(2000)` held with room: 4.99× in the noisy run versus 1.9–2.1× in the quiet
one) and the 2 s ceiling. A third run, taken while five agents shared the core,
showed the same two shapes — ~2× per doubling up to 2000 and 4.4–6.4× from 2000 to
4000 — i.e. the ratio drifts toward the bound as contention rises without ever
exceeding it. So a red run on a heavily loaded box is more likely than a red run
in isolation; the response is to re-run on an idle box, never to raise the bound.
The invariant that holds is the *bound*, not any
particular microsecond count; if these ever become a quoted performance claim they
must be re-measured with the JMH harness under `benchmark/`, not with ScalaTest.

## 7. What this document does not establish

Beyond the per-invariant exclusions above, the following are **not** claims of
this verification effort:

- **Correctness of `RE2Machine`.** It is *known* to be unsound for anchored full
  match when a left alternative completes the pattern on a proper prefix (§1.1);
  the alternation-free result in §1b is the only agreement claim made for it.
- **Full-stack equivalence.** Only the runtime engines plus a fixed corpus for
  the staged Prog matcher are covered. The staged *linear* engine is not wired
  into `Regex` at all (the staging block in `macro.scala` is commented out), so
  no staged-linear path is claimed to work, let alone verified. The public
  `Regex` façade, `findPrefixOf`/`findFirstIn`/`split`/`unapplySeq`, and the
  `String.regex` macro's code path are exercised by their own unit suites, not by
  these invariants.
- **Java parity wholesale.** Agreement is asserted for *full-match verdicts* over
  a subset, and capture **text** over a capture-safe subset
  (`RegexPropertyTests`). Java's capture-leak wart means offset-level parity
  inside quantified groups is impossible by design — a divergence these suites
  must not be "fixed" into hiding.
- **Unicode.** The generator is ASCII. Surrogate pairs, `Pattern`'s
  `AllSet = [0, 0x1ffff]`, case folding (explicitly TODO in `Inst.matchRune`) and
  code points above the BMP are untested here.
- **Anchors and zero-width assertions.** Not implemented by the parser; nothing
  in these suites would catch a future implementation being wrong.
- **Backreferences, lookaround, atomic groups, possessive quantifiers.** Same:
  absent from the front end.
- **Thread-safety / concurrency.** See invariant 3.
- **Performance in general.** Only invariant 4 makes a performance claim, and
  only for the linear engine on four patterns.
- **Memory/stack bounds.** `EngineStackRobustnessTests` covers the CPS stack
  limit separately; the allocation claims in `docs/backoffs-completeness.md` are
  JMH/GC-profiler measurements, not assertions in this suite.
