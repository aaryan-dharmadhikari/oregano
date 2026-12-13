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
live in `oregano/shared/src/test`. Of those, the JVM and Scala.js targets were
executed (§6.1).

Running the Scala.js suite properly (it had been left at ten tests) found two
platform problems that had nothing to do with the engines:

- **Stack overflow is platform-specific.** The JVM throws `StackOverflowError`;
  Scala.js throws `JavaScriptException` wrapping `RangeError: Maximum call stack size
  exceeded`. `EngineStackRobustnessTests` only caught the JVM form, so on JS the overflow
  propagated as a test error instead of being the result it measures. Fixed with a
  portable `isStackOverflow`.
- **The JS `java.util.regex` is a port, not OpenJDK**, and it disagrees on what a group
  inside a repetition captures after an iteration that matched empty: OpenJDK keeps
  `(0,0)`, the port reports unset. Any java-oracle suite run against it tests the port
  rather than Oregano, so `StagedProgCaptureDifferentialTests`,
  `BackoffsCompletenessProperties`, `CaptureSanityProperties`, `DeterminismProperties` and
  `RegexPropertyTests` are excluded from the JS target in `build.sbt`, with that reason.
  After both fixes the JS suite runs **141 tests, 0 failed**. `NativePlatform` is built by CI on
every push and runs its own 160-odd tests; that is how the *same* port divergence was confirmed a
second time (`(a*)*b` over `"ab"`: the port says group 1 is `(0,1)`, OpenJDK and this engine say
`(1,1)`), so the native target is not just a compile check any more. Locally there is no clang, so
`oreganoNative/Test/compile` is the furthest this box goes. The shared generator lives in
`oregano/shared/src/test/scala/oregano/internal/InvariantGenerators.scala`.

## Conventions used throughout

- **Full match only.** "Matches" always means *anchored at both ends*, i.e.
  `java.util.regex.Matcher.matches`, `CPSMatcher.matches`, `BacktrackVM.matches`
  and `RE2Machine.matches` with `anchorEnd = true`. Prefix/`find` semantics are
  covered in three places: check 5 runs `CPSMatcher.find` against java's `find`,
  check 5b runs `CPSMatcher.findPrefix` against java's `lookingAt`, both over the
  generated domain, and check 4 runs `findPrefixOf` / `findFirstIn` through the
  public macro API on a fixed corpus.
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

`RE2Machine` now evaluates the zero-width assertions in its epsilon closure as well, so it
agrees with java on the whole generated domain, including the assertion programs that used to
be its one carve-out. The earlier refusal is retained only as a defensive path for a genuinely
unsupported instruction.
The engine had a queue-cut defect — §1.1 — which is now fixed and held by a green
check over the generated domain (§1.1: 891 cases in the recorded run; the exact split
depends on how many draws contain an assertion, so the test prints it rather than
asserting it).

**Check.** `EngineAgreementProperties` (`oregano/jvm/src/test`) — thirteen tests, all
green:

1. **Green.** 1,000 generated `(re, s)` cases: `BacktrackVM` and `CPSMatcher` versus
   java. Engines that *throw* are reported as a distinct outcome
   (`Left("… threw …")`) rather than silently skipped, and the property
   self-checks for **non-vacuity** (the sample must contain both accepting and
   rejecting cases, or "all agree" would be trivially satisfiable by a generator
   that only produces non-matches).
2. **Green.** The same two engines on a fixed list of 8 long inputs (60–300 characters)
   over fixed-width and one-level loops, where the search stays polynomial. These are
   the only cases long enough to exercise the Backoffs `(width, count)` arithmetic over
   dozens of iterations and the exit continuation at every prefix of the run.
   `RE2Machine` runs on these too, now as an ordinary agreement check (§1.1 fixed). A *generated* wide-input ladder was
   tried first and removed: random patterns such as `((a*)*)*b` make the backtracking
   engines — and `java.util.regex` itself — exponential, so it hung for over twelve
   minutes of CPU. Measured on this box, `BacktrackVM` on `((a*)*)*b` costs 10 ms at
   n = 8, 90 ms at n = 10, 486 ms at n = 14 and 1.4 s at n = 15 — roughly ×3 per extra
   character, so a 16-character draw is already seconds and one more nesting level is
   minutes. Deep-iteration coverage instead comes from invariant 5, which
   enumerates every string up to length 8 for its 17 families.
3. **Green.** Capture-offset parity with java over the generated domain, quantified
   capturing groups included; two documented divergences outside it — see invariant 2.
3b. **Green.** The two capture divergences, each pinned with both sides asserted: the
   zero-width body in a repetition, and java's leak (three witnesses, plus a laminarity
   check showing java's span escapes its parent group and Oregano's does not).
4. **Green.** Full stack through the public `"re".regex` macro: 12 fixed cases
   checking verdict, capture offsets, `findPrefixOf`, `findFirstIn` and `split`
   against java, plus 5 `unapplySeq` cases (nulls included). This is the check that
   found §1.2.
5. **Green.** Search semantics: `CPSMatcher.find` versus java's `Matcher.find` over the
   same 1,000 generated cases. This is *not* `findPrefixOf` — `CPSMatcher.find` tries
   every start position, so java's `find` is its oracle.
5b. **Green.** Prefix semantics: `CPSMatcher.findPrefix` versus java's `lookingAt`
   over the same 1,000 generated cases. This exists because `findPrefixOf` is only
   reachable through the compile-time macro, so check 4 can only cover it on
   hand-written cases; `findPrefix` is the same call (`makeMatcher(input, 0,
   anchorEnd = false)`) exposed so the property can be generated.
6. **Green.** `split` on 14 fixed cases, including separators that can match the
   empty string and empty fields at both ends.
7. **Green.** `unapplySeq` versus `Matcher.group(i)`.
8. **Green.** The two former `RE2Machine` counterexamples — `a|ab` on `"ab"` and
   `b*(([b][a]))*` on `"ba"` — plus the nearby rejections, so the fix cannot be a
   blanket "always true" (§1.1).
9. **Green.** `RE2Machine` versus java over the generated domain, with the 109/1,000
   cases that contain a zero-width assertion skipped by name (those throw
   `bad inst: EMPTY_WIDTH`; §1.3, §7). This is now a positive agreement claim, and it
   is the check that would have caught the queue cut.
10. **Green.** `findFirstIn` on the empty input, and java's leftmost semantics for
    `find` (§1.2).
11. **Green.** `split` on the empty input (§1.2).

There was no green "RE2Machine agrees" property for most of this unit's life. One
existed — restricted to alternation-free patterns — and it went red with
`b*(([b][a]))*` on `"ba"`, so §1b was withdrawn rather than narrowed; the violation
then lived in two `pendingUntilFixed` checks so it could not be closed by deleting the
test. They were un-pended when the queue cut was fixed, which is the only way this
document lets a defect disappear: the same check, green.

Why this is not a tautology: the three engines share only the Prog IR (and
`CPSMatcher` does not even share that — it walks `Pattern` directly). They use
three unrelated control structures (an explicit choice-point stack, staged
continuations, a Pike/Thompson thread list), so agreement pins down the lowering,
the greedy/leftmost-first precedence rules and the anchoring convention at once.

**Domain.** Patterns: literals over `{a, b, c}`; classes as plain sets `[abc]`,
negations `[^…]` and ranges `[a-c]`; the predefined classes `\d \D \w \W \s \S \h \H
\v \V` and `\R`; `\p{…}`/`\P{…}`; `\Q…\E`; `.`; `|`; concatenation; the quantifiers
`*`, `+`, `?`, `{n}`, `{n,}`, `{n,m}` with bounds ≤ 2; capturing `(…)`; non-capturing
`(?:…)`; the zero-width assertions `^ $ \b \B \A \z \Z`; nesting depth ≤ 2;
length ≤ 30. Inputs: ≤ 6 characters over `{a, b, c}` for the sampled properties, plus
the 8 fixed long inputs above. 1,000 cases per property.

The generator is checked to be productive rather than assumed so, by a test rather
than a one-off measurement: 2,000 sampled patterns, **2,000 accepted, 0 rejected**
(758 further draws were dropped by `suchThat`, which is the filter doing its job, not a
parse failure). Among the accepted patterns `.` occurs 182 times, a class 1,268
(negated 254), `|` 527, a capturing group 771, a counted repetition 797, `\Q…\E` 520,
`\p{…}` 106, and a zero-width assertion 549.

**Exclusions.** Lazy quantifiers (`a*?`, `a+?`, `a??`, `{n,m}?`) are outside this
generator's domain because the generator predates their implementation; they are
covered separately in §9.10. Lookaround,
backreferences and named groups have no production at all, so they cannot reach an
engine through the string API. `&&` class intersection is supported by the parser
but not generated; `\p{IsGreek}`-style Unicode properties and the
`UNICODE_CHARACTER_CLASS` names are neither implemented nor generated; `\G` is
declared in the AST but has no production. A quantifier after `\Q…\E` binds to the
last quoted character, as in java (`\Qab\E?` is `ab?`); the generator emits quotes
bare, so that binding is exercised only by the fixed cases of check 4.

Two consequences of the alphabet deserve stating rather than glossing. First,
`.` is only tested as "matches exactly one non-newline character" — inputs never
contain a newline, so the `.`-versus-`\n` case is not covered. Second, `\d`, `\w`
and `\s` match nothing over `{a, b, c}`, so what is verified for them is the
*mismatch* path (and, via `\D \W \S`, the match path of an all-set class); that
`\d` matches `'5'` is not tested here. Capture values are not compared in this
suite (only verdicts) — see invariant 2.

### 1.1 Fixed during integration: `RE2Machine` cut the queue on every `MATCH`

**What was wrong.** `RE2Machine` returned `false` where every other engine — and
`java.util.regex` — returned `true`:

```
RE2Machine("a|ab") on "ab"              ==  false     java / BacktrackVM / CPSMatcher == true
RE2Machine("b*(([b][a]))*") on "ba"     ==  false     java == true
```

**Cause.** In `RE2Machine.step`, the accepted-match guard and the four statements it was
meant to cover all sat at the same indentation. In Scala 3 only the first line is the
`then` body, so `Array.copy(t.cap, 0, matchcap, 0, ncap)`, `matchedHere = true` and
`free(runq, j + 1)` ran on *every* `MATCH` thread, mid-input ones included. Recording a
mid-input match is harmless in itself; the cut is not. `free(runq, j + 1)` discards the
lower-priority threads behind the `MATCH`, and at a non-final position those threads can
be the only ones that consume the rest of the input. For `a|ab` on `"ab"` the left
alternative reaches `MATCH` at position 1, the cut fires, the right alternative dies, and
the input is never fully consumed.

**Why the `|` was a red herring.** The trigger is queue order, not syntax: an outer loop's
exit chain is expanded while inner-loop body threads are still being appended, so `MATCH`
can sit ahead of a live thread with no alternation at all — `b*(([b][a]))*` on `"ba"` is
the witness.

**Fix.** The four statements are now braced under the guard, so recording and cutting are
both gated on `anchorEnd && rune == -1 || !anchorEnd`.

**Evidence.** The two former counterexamples are ordinary green checks, and the generated
domain now has a positive agreement claim instead of a pinned violation:
`RE2Machine` = java on **891** sampled cases, with 109 skipped because the program
contains a zero-width assertion (`bad inst: EMPTY_WIDTH` — §1.3, §7). That check is
`pendingUntilFixed` no more.

### 1.2 Fixed during integration: `findFirstIn` and `split` on the empty input

**What was wrong.** On an empty input the public façade reported no match at all:

```
".*".regex.findFirstIn("")  ==  None     java Matcher.find("") == Some("")
",".regex.split("")         ==  []       java Pattern.split("") == [""]
```

**Cause.** `macro.scala` generated `while (pos < len)`, so with `len == 0` the loop body
never ran: no start position was tried, and the no-match fallback produced an empty array
instead of java's single empty field. `findPrefixOf` was never affected — it calls the
prefix finder at position 0 without a loop.

**Fix.** The loop now runs to `pos <= len`, which is also the position java's `find` uses
for an empty match at the end of a non-empty input, and `split` states java's empty-input
rule before the scan (`if (len == 0) return Array("")`).

One subtlety worth recording, because the first version of the test got it wrong: java's
`find` is *leftmost*, so `"a*".regex.findFirstIn("ba")` is `Some("")` — the empty match at
position 0 — not `Some("a")`. Checked against java rather than assumed.

**Status.** Both former defects are ordinary green checks. Splitting a non-empty input
agrees with `java.util.regex.Pattern.split` on all 14 fixed cases, including separators
that can match the empty string and empty fields at both ends.

### 1.3 Fixed during integration: `RE2Machine` was not exception-safe

**What happened.** A call that threw `bad inst: EMPTY_WIDTH` left the instance's first
queue populated, so the next call on the same instance found the slot already taken,
skipped the unsupported instruction, and returned a verdict instead of failing the same
way.

```
call 1 on ""   ->  throw(bad inst: EMPTY_WIDTH)
call 2 on "a"  ->  false        <- answered where it had to throw
call 3 on ""   ->  throw(bad inst: EMPTY_WIDTH)
```

**Mechanism.** `RE2Machine.matches` seeded the first queue with `add(prog.start, 0, …)`.
`add` throws on `InstOp.EMPTY_WIDTH` — the zero-width assertions u3 wired through the
parser have no RE2 lowering — *after* writing the thread slot for that position. The
exception escaped without clearing either queue, and the presence test
(`sparse(pc) < size && densePcs(sparse(pc)) == pc`) then saw the slot as taken, so the
instruction was never evaluated on the next call. The machine answered the question
"does this program match" without running part of the program.

**Fix.** `matches` now wraps the body in `try`/`catch` and clears both queues before
rethrowing, so a machine that threw once throws again on the same program. The contract
is still "throws", not "works": there is no RE2 lowering for the assertions. (The macro
path is fine here — its codegen aborts at compile time with `Unsupported op:
EMPTY_WIDTH` rather than matching without the assertion; see §7.) The difference is that
the failure is now loud and repeatable instead of a one-off.

**Held by.** `DeterminismProperties`, "report the same verdict on a reused RE2Machine
after a call that threw" — green since the fix. The properties that reuse a machine
across inputs still skip programs containing `EMPTY_WIDTH` (explicitly, via
`hasEmptyWidth`), because those cannot be matched at all on this engine.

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

**Check.** Two halves.

*Well-formedness* — `CaptureSanityProperties` (`oregano/shared/src/test`), 1,000
generated cases (the results table's `1,000 × 2` is the two properties); (1)–(4) in one property, (5) in a second. No java involved, so
this runs on the JVM, Scala.js and Scala Native.

*Offset parity* — `EngineAgreementProperties` (`oregano/jvm/src/test`), the same
generator, no restriction: 1,000 generated cases asserting the strong form of the
statement — not merely that the spans are sane, but that `arr(2i), arr(2i+1)` equals
`java.Matcher.start(i), end(i)` for every group `i`, unset groups included (`java`
reports an unset group as `-1, -1`, like Oregano). This is where invariant 2 makes a
*parity* claim rather than a sanity one.

This property used to exclude quantified capturing groups (`(a)*`) wholesale, on the
theory that java's capture leak lived there. The theory was right about the leak and
wrong about its trigger. Fifteen cases with quantified capturing groups and a
backtrack — `(a)*a` on `"aaa"`, `(a){1,3}a`, `(a)*(a)`, `((a)*)*a`, `(a|ab)*c`,
`(a)*ab`, `(ab)*a`, `(a*)*a`, `((a)(b))*c`, `((ab)|(a))*c`, … — agree with java on
every group, so the exclusion was cutting out the shapes that do *not* diverge.

Java's leak needs three things at once: a group **nested** inside a quantified group, a
backtrack, and the abandoned iteration having captured. `docs/capture-semantics.md`
gives three witnesses and all three reproduce exactly:

```
((a))+(a)        on "aa"    java g2 = (1,2)   Oregano g2 = (0,1)
(([c])[b])+(cb)  on "cbcb"  java g2 = (2,3)   Oregano g2 = (0,1)
(([ac]))*c       on "c"     java g2 = (0,1)   Oregano g2 = -1,-1
```

The generator cannot build that shape, which is why parity holds over the whole
generated domain even though it does not hold in general.

Removing the restriction also paid for itself with a *second*, different divergence:
a **zero-width body inside a repetition**. `(\B){0,}` on `""` reports group 1 as
`(0, 0)` in Oregano and `-1, -1` in java, because java's loop node restores the
capture groups of an iteration that consumed nothing while Oregano keeps the span it
recorded — arguably the better answer, since the group did participate. The property states this per group rather than by skipping patterns: where java
reports a group unset, Oregano may report nothing **or a zero-width span**, and
nothing else. Two earlier attempts at a skip rule are recorded here because both
failed in the same way. The first enumerated assertion syntax (`\b`, `\B`, `^`, `$`)
and `[a]*((\Z))*` walked through it; the second asked java whether the group's body
matches `""`, and that is context-blind — `\b` matches `""` nowhere but matches
zero-width at the start of `"a"`, so the rule excluded the wrong set. A per-group
predicate on the result cannot go stale and needs no notion of emptiness at all.

Clause (5) is worth stating explicitly rather than treating as a nicety: a
capture is written between its own entry and exit, so a correct rollback makes
the winning match's spans laminar. The one well-known regex engine behaviour that
violates it is Java/PCRE's *capture leak on quantifier backtracking*
(`docs/capture-semantics.md`), which Oregano deliberately does not copy. Clause
(5) is therefore the executable form of that design decision, and it would flag
any future "bug-for-bug compatibility" patch that reintroduced the leak.

**Domain.** As invariant 1 — the same generator, including patterns where a
capturing group sits inside a quantified subexpression, since offset parity now
covers those too. Patterns with a counted repetition (`{n}`, `{n,m}`) over a body that
could match empty are excluded (`ambiguousCountedRep`), conservatively: any `*`, `+`,
`?` or `|` inside a group in a pattern that also uses `{`. Over-exclusion makes the
property smaller; under-exclusion makes it flake, since the seeds are fresh each run.

**Exclusions.** Three shapes differ from java, all documented and all pinned:

1. *Quantifier backtracking past a nested capture* — java's leak, three witnesses
   above, owned by `docs/capture-semantics.md`. The generator cannot produce the
   shape, so it costs the property nothing, but a claim of offset parity *in general*
   would be false and this document does not make one.
2. *Zero-width body inside a repetition* — `(\B){0,}` on `""`: java unsets the group,
   Oregano reports `(0, 0)`. Handled per group by the rule above rather than skipped.
3. *Counted repetition over a body that can match empty* — `(\b|\u0000?(\p{Alpha})){4}`
   on `"a"`: both engines satisfy the count with different iteration sequences, and
   java reports group 1 as the empty `\b` iteration while Oregano reports the
   iteration that consumed `"a"`. Both are valid matches; the difference is priority
   order, not correctness, and it is unrelated to (2).

Everything else is covered, quantified capturing groups included.
Text-level parity is asserted separately by `RegexPropertyTests`
(`genCaptureSafeRegex`) and offset-wise on wart-free fixed patterns by
`StagedProgCaptureDifferentialTests`. `BacktrackVM` has no capture support at all
(boolean only), so it contributes nothing here. The linear engine's
`matchcap`/`submatches` are span-checked — length, bounds, ordering, group 0 = the
whole input on a match, and *nothing at all* on a miss — over 1,000 generated cases,
but not compared to java: the claim is "whatever it reports is a valid answer", not
"it picks the same spans". Writing that check found the fifth engine defect of this
unit: a failed `RE2Machine` match left `submatches` as `[0, -1]`, half of group 0
written and half stale, so a caller that read the buffer after a miss got a span that is neither a match
nor an unset group. `runMatch` now clears the array on a miss, and the exception path
clears it too. Parity for the linear engine's captures would need a POSIX-vs-greedy
argument this document is not prepared to make. Captures from `Regex`'s public `matchesWithCaps` path are covered
twice now: directly by §1 check 4 (offsets against java on the 12-case macro
corpus) and indirectly by invariant 5's staged-Prog-vs-staged-CPS slot comparison.
The one `Regex` path that is *not* meaningful to test is the runtime factory
`Regex.runtime`, which delegates to `scala.util.matching.Regex` — i.e. to java —
so testing it would test Java rather than Oregano.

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
Scala.js) is not compared by this suite either; the shared suites compiling and
passing on both targets is not the same as a cross-backend differential.

## 4. Linear scaling on pathological patterns

**Statement.** For the canonical catastrophic-backtracking shapes, the Pike/Thompson
engine's work is linear in the input length: each doubling of the input at most
doubles the number of queue entries the simulation examines (`visits(2n) ≤ 8 · visits(n)`,
the band being four times the 2× a linear simulation shows).

**Why work and not time.** The first version of this invariant asserted a wall-clock
bound. It was abandoned because the box cannot support the claim: the same pattern
measured 63 / 740 / 196 µs across three sizes, and 185 / 364 / 487 / 977 / 308 / 613 µs
across six — non-monotonic, i.e. noise, since a linear engine cannot take *less* time on
twice the input. `RE2Machine.threadVisits` counts the queue entries examined, which is
deterministic for a given (pattern, input) and is exactly what "linear" is a claim about.
Timings are still printed, labelled informational, and never asserted.

**Check.** `LinearScalingProperties` (`oregano/jvm/src/test`). Six patterns on `"a" * n`
for n ∈ {1000, 2000, 4000, 8000}: `(a*)*b`, `(a|aa)*c`, `(a+)+b`, `(a|a)*b`, plus
`(a|[ab])*c` and `.*b`, so that the rune test's spelling varies alongside the shape —
linearity should depend on `prog.numInst`, not on how a character test is written. Each
case first asserts the verdict (`false` — every shape has no trailing `b`/`c`, so the
answer is derived from the pattern, not from java, which does not finish `(a+)+b` at these
lengths), then measures the visit count of one match after a warm-up match has grown the
thread pool.

The measured counts are exactly linear:

| pattern | n = 1000 | n = 2000 | n = 4000 | n = 8000 |
|---|---:|---:|---:|---:|
| `(a*)*b` | 6,006 | 12,006 | 24,006 | 48,006 |
| `(a|aa)*c` | 8,006 | 16,006 | 32,006 | 64,006 |
| `(a+)+b` | 9,999 | 19,999 | 39,999 | 79,999 |
| `(a|a)*b` | 7,006 | 14,006 | 28,006 | 56,006 |
| `(a|[ab])*c` | 7,006 | 14,006 | 28,006 | 56,006 |
| `.*b` | 3,003 | 6,003 | 12,003 | 24,003 |

The slope is the program size, the offset a constant, and the 8× band is never remotely
approached. The same suite also pins `ProgAnalysis.loopSafety`'s classification of each
program (five are `Consumes` on every loop; `(a*)*b`'s outer loop is `Guarded`, because
its body `(a*)*` can match empty), so the measurement is tied to a structural fact rather
than standing alone.

**Domain.** Six patterns × four lengths, single-threaded, `taskset`-pinned, JVM.

**Exclusions.** This does **not** claim anything about the backtracking engines:
`BacktrackVM`, `CPSMatcher` and the staged Prog matcher are exponential on exactly these
patterns by construction (Theorem 2, `docs/backoffs-completeness.md`) and are not
measured. Oregano therefore makes **no ReDoS-resistance claim** in general — only "the
linear engine's work is linear". Allocation and constant factors are out of scope (JMH
suites under `benchmark/`). The patterns are all ambiguous nested-quantifier shapes; no
claim is made about huge `prog.numInst`, large alphabets or non-ASCII input. And the
counter is a proxy: it counts queue entries examined, so it would not see superlinearity
that lived *inside* one entry's constant work — nothing in the engine does per-entry work
proportional to the input, but the counter cannot prove that negative.

## 4b. Prefilters: rejecting without searching

**Statement.** Before any engine runs, a necessary condition is checked: the input is
long enough, contains every literal character the pattern requires, and -- for a full
match -- starts and ends with the pattern's literal prefix and suffix. A rejection is
therefore reached in one linear scan instead of an exponential one.

**Check.** `PrefilterTests` (`oregano/shared/src/test`) asserts the analysis on the
shapes it is easy to get wrong; the engine-agreement suites are the second net, since a
wrong necessary condition turns a true match into a false one and 1,000 generated cases
per property compare against `java.util.regex`.

**Evidence.** `(?:a+)+b` on `"a" * 24`: `BacktrackVM` 541 ms → 0.39 ms, `CPSMatcher`
1,574 ms → 1.6 ms; the staged path lands at 0.03–0.05 ms for all five pathological
patterns, independent of n.

**The staged API beyond `matches`.** `findPrefixOf` / `findFirstIn` / `split` /
`unapplySeq` are hand-written in `macro.scala` and had no differential test; `matches` was
covered by the generated property test. `StagedApiTests` compares all four to
`java.util.regex`. Two defects fell out:

- staged `split` kept trailing empty pieces, so `"[a-c]*".split("a")` gave `[""]` where
  java gives `[]`;
- staged `unapplySeq` and `runtimeEngine.unapplySeq` disagreed about group 0 — a Scala
  extractor binds the *groups*, so group 0 must be dropped, which the staged one did and
  the runtime engine did not;
- staged `unapplySeq` *dropped* unmatched groups instead of reporting `null`, so `(a)|(b)`
  on `"a"` gave `List("a")` where java and Scala both give `List("a", null)`. A shorter
  list is a different answer, not a formatting choice.

`StagedApiProperties` then does the same over random inputs: six patterns, strings up to
length 6 over `{a,b,c,-}`, all four entry points -- 2 400 comparisons, all agreeing. The
fixed table found the defects; the random sweep is what says the fixes generalise.

**The runtime engine's search methods.** `Regex.runtimeEngine` is what a non-stageable
program becomes, so its `findPrefixOf`/`findFirstIn`/`split`/`unapplySeq` are checked
against `java.util.regex` directly (`RuntimeEngineTests`, 7 patterns × 14 inputs). That
found a real bug: `split` had ignored java's rules about the leading empty piece and
trailing empty pieces, so `"ab".split("(?:a+)+b")` gave `["", ""]` where java gives `[]`
and `"abc"` gave `["c"]` where java gives `["", "c"]`.

**Counted repetition, exhaustively.** `{n,m}` has produced more trouble on this branch than any
other construct: it could not be staged at all, it exhausted the compiler heap once `NOP` was
handled, and the Backoffs fast path exists because fixed-width repetition is where a backtracker
goes exponential. `CountingProperties` takes 13 patterns — including the degenerate bounds no
example reaches (`a{0}`, `a{0,0}`, `a{0,1}`, `a{2,}`) and the capture-carrying ones
(`(a*){2}`, `(a?){2}`, `(a|ab){1,2}`) — and matches every string over `{a,b}` of length 0…4 on
both engines, with capture spans compared to java. 403 cases per engine, all agreeing.

**What the parser accepts.** The escape gap was found by accident, in a test about character
classes, so `ParserDifferential` asks it directly: a corpus of ~60 patterns covering literals,
escapes, classes, groups, alternation, nesting, quantifiers, anchors and the malformed forms a
parser must reject — checked in both directions, because a parser that accepts too much
silently changes what a pattern means. Lazy quantifiers are now implemented and checked
separately in §9.10. One divergence came out, pinned with a set that fails loudly if the pin
rots:

- **Oregano accepts two patterns java rejects.** `a**` (java: a quantifier cannot follow a
  quantifier) and `[a-\d]` (java: a range endpoint cannot be a class escape). Both need a
  change in how postfix operators and class ranges compose.

**Character classes, exhaustively.** `parser.scala` carries a FIXME about "non-exhaustive
sets", and class membership is where the `Diet[Int]` range arithmetic lives.
`CharClassProperties` matches 17 classes — negation, adjacent ranges, `[\w-]`, `[\t-\r]`,
`\D`/`\W`/`\S` — against *every* character U+0000…U+00FF on both the staged path and the
runtime engine: 8 704 comparisons, all agreeing with java. The FIXME is about `keyChars`
metacharacter coverage rather than class membership, which is why no class disagrees.

One real gap fell out of writing it: `"[\]]".regex` **did not compile**, where java reads it
as a class containing `]`. `Regex.runtime("[\]]")` (java-backed) accepts it, so the defect was
in the parser.

Cause: `charEsc` accepted only `\\`, `\.` and the alphanumeric escapes, so a backslash could
not escape a *metacharacter* at all -- `"\*".regex`, `"\]".regex`, `"\{".regex` and
`"\$".regex` all failed to parse. The parser now follows java's rule: a backslash before a
non-alphanumeric is that literal character. Alphanumerics stay excluded on purpose, because
`\d`/`\w`/`\s`/`\b` are defined escapes and an unknown one (`\q`) is an error in java
rather than a silent literal.

`CharClassProperties` now includes `[\]]`, `\*`, `\]`, `\-`, `\$` and `\{`, so the fix is
pinned rather than recalled.

**Which match is reported.** The unanchored Pike VM is the most recently changed code and
was the least covered -- `RuntimeEngineTests` compares it to java on seven patterns ×
fourteen hand-picked inputs. `RuntimeEngineFindProperties` samples instead: the same seven
patterns, strings of length 0..7 over `{a,b,c,z}`, and both the staged path and
`runtimeEngine`, against java's `find`, `lookingAt` and `split`. The shapes that matter are
the ones where leftmost-*first* and leftmost-*longest* disagree -- `(ab|a)+c`, `(a?)+b` --
because a Pike VM that seeds start threads in the wrong order passes every "found something"
test and still reports a match java would not. All green on the first run.

**Capture hand-off, and its one hole.** `matchesWithCaps` is budgeted as well: `RE2Machine` already
threaded a capture array per Pike-VM thread, so `matchesWithCaps` is the verdict search with
the spans kept. `CaptureFallbackTests` forces the hand-off with a one-step budget and
compares the spans to `java.util.regex` exactly on six patterns, plus asserts that forcing
the hand-off never changes the answer.

The hole is structural, not measured: a program containing a zero-width assertion cannot be
lowered to the Pike VM, so that path runs the CPS matcher with no budget. `CapsBudgetProbe`
says how much that costs today — `(a?){12}b`, `(a|a?)+c` and `(?:a+)+b` on
`lit + "a"*n + "z"` are 0.08–1.9 ms flat at n = 16…32, and the assertion witness
`(\b|a{0,3})+b` is 0.06–0.14 ms flat to n = 96. So the budget is missing where the argument
needs it, and no witness has yet been found that makes it visible; that is a weaker claim
than "unbudgeted and therefore unsafe", and it is the one the evidence supports.

**Staged ReDoS.** The staged matcher inlines the backtracker, so the runtime step budgets
did not reach it: `"(?:a+)+b".regex` grew 2.2 → 31.6 ms over n = 12…22 on inputs that
satisfy every prefilter condition, and `(a*)*b` reached 51.6 ms. Splicing a `Prog` into
user code is not possible (instruction types are package-private), so
`BacktrackingProgMatcher.isLinearlySearchable` decides statically whether to stage at all:
a loop body containing a nested loop or a variable-width alternation is not staged, and the
matcher becomes a call into `Regex.runtimeEngine`, which runs the budgeted `BacktrackVM`.
The same inputs are then flat at 1.6–6 ms. A one-character alternation (`(a|b)`) is fixed
width and stays staged.

**Staged stack depth.** `(a|b)*c` was staged through the *recursive* continuation path —
one stack frame per iteration — and overflowed on a long input. A one-character
alternation (both branches a single rune, rejoining at the same instruction) is fixed
width and unambiguous, which is exactly the soundness condition for Backoffs (Theorem 1,
`docs/backoffs-completeness.md`), yet `bodyNeedsRecursivePath` rejected any `ALT`
conservatively. It now accepts that shape, so the loop compiles to the iterative scan:
`(a|b)*c` on 16 384 characters matches in 3.2 ms where it previously threw
`StackOverflowError`, and 3.7× faster than delegating to the runtime matcher (11.6 ms).
`EngineStackRobustnessTests` pins it.

A 1 048 577-character input matches in 49 ms, so there is no length cliff left in the
staged path. An earlier note here claimed one at ~1M; that was a bug in the probe, not in
the engine: the probe wrote `("ab" * (len / 2) + "c").regex`, building the *pattern* from
the input, which is not a compile-time literal and so went to `Regex.runtime` and had java
compile a million-character pattern. `benchmark/.../MillionProbe.scala` measures the
staged matcher directly and is the evidence for the numbers above.

**Staged code size.** The staged matcher threads its continuation by splicing, so an
`ALT` duplicates the continuation into both branches and the generated code is exponential
in the number of alternations along a path. `(a?){12}b` is twelve nested alternations: it
used to exhaust the compiler's heap (and, once `NOP` was handled, did so reliably).
`BacktrackingProgMatcher` now counts expansions and, past 20 000, the macro emits a
warning and builds the **runtime** matcher instead of the staged one — `X.regex` always
produces something that works. The runtime matcher delegates to `java.util.regex` for
`matches`/`find`/`split` (Oregano's `CPSMatcher` answers `matchesWithCaps`), which is why
these patterns are fast rather than merely bounded: measured 0.02–2 ms across n = 12…24 on
`(a?){12}b` and `(a|a?){8}b`.

**Exclusions.** It buys nothing when the required characters *are* present — the
exponential remains, and §4's linear-engine claim is unaffected. `docs/pathology-report.md`
measures exactly that boundary: `(a?){12}b` and `(a|a?){8}b` grew 247× and 448× per two
characters *after* the filter passes, where `RE2Machine` stays linear on both. That is
now a budgeted fallback — `BacktrackVM` and `CPSMatcher` run under an
`8 × n × program-size` step budget and hand the program to the linear engine when it is
exhausted — so both are flat at ~0.8 ms
and no pattern in the bench corpus is superlinear. Zero-width assertions are lowered by
`RE2Machine` too, so those programs can use the same bounded fallback; only a genuinely
unsupported instruction would leave the backtracker unbounded. It is not a
Boyer–Moore search and has no first-character bitmap. Full analysis and the next steps
are in `docs/prefilters.md`.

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

**Check.** `BackoffsCompletenessProperties` (`oregano/shared/src/test`). Seventeen
pattern families from the repo's own corpus, each enumerated **exhaustively**
over its alphabet (`InvariantGenerators.allStrings`), not sampled: 13,548 strings
in total, run twice (boolean sweep and capture-slot sweep). The corpus itself lives
in `BackoffsFamilies` (shared test) so a second suite can sweep it too.

Agreement between two engines is necessary but not sufficient: they can share a
lowering bug and agree on the same wrong answer. So the JVM suite sweeps the same
13,548 `(family, string)` pairs against `java.util.regex` as the tie-break
(`EngineAgreementProperties`; the run reports `checked 13548 (family, string) pairs against java`).
Both staged engines match the external oracle on every one. Per family the suite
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
| `(a\|b\|c)*d` | `abcd` | 5 | 1365 | recursive (any ALT) |
| `(ab\|ba)*c` | `abc` | 6 | 1093 | recursive (equal-width ALT of width 2) |
| `((ab)+)*c` | `abc` | 4 | 121 | recursive (loop in loop in loop) |
| `((a*)b*)bc` | `abc` | 5 | 364 | mixed (sequential loops) |

The `side of the boundary` column is derived from the routing rule
(`bodyNeedsRecursivePath`: no `ALT` and no nested `LOOP` in the body) by inspection.
That decision is not observable from a test process — the router is a private
compile-time function and the two paths are required to agree on results — so the
column documents the *intent* of each family, not an assertion. A family mislabelled
here would still be verified for correctness, just not for covering the side it is
listed under.

**Domain.** The seventeen families above, every string over the stated alphabet up
to the stated length. The staged matchers require string *literals*, so the
family list is fixed at compile time — this is the one invariant whose domain
cannot be extended by a generator. The list is a single shared `val`
(`BackoffsFamilies.all`), so the java tie-break sweeps exactly the same corpus
rather than a copy that could drift.

**Exclusions.** Bounded string length: a missing chain that only appears at
length ≥ 7 (or beyond a family's alphabet) is not detected — the exhaustive
sweep is a refutation test, and Theorem 1 is the proof it shadows. Only
`BacktrackingProgMatcher` (staged Prog) is compared to `CPSMatcher` (staged CPS);
`BacktrackVM` is a third implementation over the same IR but is not compared here
(it is, in invariant 1). Verdicts *are* compared against `java.util.regex` (the
tie-break above); capture **slots** are not compared there, because that corpus
exists to tie the two engines' verdicts to an external oracle, and slot-level parity
is invariant 2's job (1,000 generated cases plus the two documented divergences). Non-greedy `*?`/`+?`, bounded repetition, atomic/possessive groups (Avenue C
in `docs/backoffs-completeness.md`) and the widened-regime avenues A/B are future
work, not covered: they do not exist in the current router or parser. Nothing
here measures performance — "Backoffs is complete on this regime" is a
correctness claim; "Backoffs is faster than CPS" is a separate, benchmarked one.

## 6. Results

Run on one core (`taskset -c 0`), JDK 21, `-Xmx1200m`; the five suites together
take ~5–7 s of test time (thirty-one tests in the five suites, 0 failures, 0 pending
as of `a7f827b`). Nothing is `pendingUntilFixed` any more: the three engine defects this
unit found — §1.1, §1.2, §1.3 — were fixed rather than pinned, which is the only way
this document lets a `VIOLATED` row become a `pass`.

| # | invariant | suite | cases | result |
|---|---|---|---:|---|
| 1a | `BacktrackVM` = `CPSMatcher` = java on full match | `EngineAgreementProperties` | 1,000 + 8 long | **pass** |
| 1b | `RE2Machine` = java on the generated domain, assertions excluded | `EngineAgreementProperties` | 1,000 (891 checked, 109 skipped) | **pass** |
| 1c | the two former `RE2Machine` counterexamples | `EngineAgreementProperties` | 4 fixed cases | **pass** (§1.1) |
| 1d | public `String.regex` macro = java (verdict, offsets, `findPrefixOf`, `findFirstIn`) | `EngineAgreementProperties` | 12 fixed cases | **pass** |
| 1e | empty input: `findFirstIn` = java, incl. the end-of-input position | `EngineAgreementProperties` | 4 fixed cases | **pass** (§1.2) |
| 1f | `split` = java, incl. zero-width separators | `EngineAgreementProperties` | 14 fixed cases | **pass** |
| 1g | `split` on the empty input | `EngineAgreementProperties` | 2 cases | **pass** (§1.2) |
| 1h | `unapplySeq` = java groups, nulls included | `EngineAgreementProperties` | 5 fixed cases | **pass** |
| 1i | search (`CPSMatcher.find`) = java `find` | `EngineAgreementProperties` | 1,000 | **pass** |
| 1j | prefix (`CPSMatcher.findPrefix`) = java `lookingAt` | `EngineAgreementProperties` | 1,000 | **pass** |
| 1k | search (`BacktrackVM.find`) = java `find` | `EngineAgreementProperties` | 1,000 | **pass** |
| 1l | the UTF-16 code-unit and POSIX-class boundaries, both sides | `EngineAgreementProperties` | 3 fixed cases | **pass** (§7) |
| 2 | capture-span sanity, incl. laminarity | `CaptureSanityProperties` | 1,000 × 2 | **pass** |
| 2b | capture-offset parity with java, quantified groups included, empty-iteration rule per group | `EngineAgreementProperties` | 1,000 | **pass** |
| 2c | the zero-width-body divergence (`(\B){0,}` on `""`), both sides pinned | `EngineAgreementProperties` | 2 fixed cases | **pass** |
| 2d | java's capture leak, both sides pinned, plus laminarity | `EngineAgreementProperties` | 3 witnesses | **pass** |
| 2e | `RE2Machine.submatches` spans well formed; no spans on a miss | `CaptureSanityProperties` | 1,000 | **pass** (§2) |
| 2f | capture *text* = java `group(i)`, unset groups `null` | `EngineAgreementProperties` | 1,000 | **pass** |
| 3 | determinism (fresh + reused artefacts) | `DeterminismProperties` | 200 × 2, 200×121, 200×121 | **pass** |
| 4 | linear work, `visits(2n) ≤ 8·visits(n)` | `LinearScalingProperties` | 6 patterns × 4 lengths | **pass** |
| 4b | prefilters are necessary conditions (never reject a match) | `PrefilterTests` | 7 analysis cases + spot checks | **pass** |
| 5 | Backoffs completeness (Thm 1) | `BackoffsCompletenessProperties` | 13,548 × 2 sweeps, 17 families | **pass** |
| 5b | the same corpus against java (tie-break) | `EngineAgreementProperties` | 13,548 pairs | **pass** |

`RE2Machine` now has agreement results of its own: the two former counterexamples
(1c) and the generated domain minus assertions (1b). It still has no lowering for the
assertions, so it cannot be handed any pattern containing one — that exclusion is the
only one left.

Invariant 4 is asserted on work, not wall clock: 6,006 → 12,006 → 24,006 → 48,006
queue visits for `(a*)*b` across n = 1000 → 8000, i.e. exactly 2× per doubling with a
constant offset, against a bound of 8×. The elapsed times from the same run were
3,106 / 3,961 / 3,606 / 1,607 µs — non-monotonic, which is why they are printed and not
asserted (§4).

Invariant 5 was green on the first run for all 17 families, both sweeps (boolean
and capture slots) — including the five families whose bodies the router sends
down the Backoffs fast-path (`(ab)*c`, `(?:ab)*c`, `(ab)+c`, `(abc)*d`, `a*b`), the
eleven it sends down the recursive path, and the one mixed case. Three of the
seventeen were added after the first green run: `(a|b|c)*d` (the router tests ALT
nodes, not branch counts), `(ab|ba)*c` (equal-width alternation of width 2 — the
case that would break if the router were tightened to treat it as fixed width
without reproof) and `((ab)+)*c` (three levels of nesting).

**Cross-check with the static analysis.** The same suite asserts what
`ProgAnalysis.loopSafety` (the CFG analysis from u9, `docs/termination.md`) says about
each measured program, so the measurement is tied to a structural fact rather than
standing alone. Five of the six are `Consumes` on every loop; `(a*)*b`'s *outer* loop is
`Guarded`, because its body `(a*)*` can match empty — its linearity up to n = 8000 rests on
the runtime empty-iteration guard and is a measurement, not a corollary. The table is
pinned per pattern, so a change in either the lowering or the analysis shows up here.

**The visit counts are a recorded run, not an assertion.** The suite asserts the 8×
doubling bound, which is a property; the exact numbers above vary with `prog.numInst`
and would move if the lowering changed, so they are evidence about this commit rather
than a claim the test enforces. The timings printed alongside them are not asserted at
all — this box produced 63/740/196 µs and 3,106/3,961/3,606/1,607 µs for the same
pattern across runs, non-monotonic in `n`, which is why invariant 4 was rebuilt around
work instead of time (§4). If a wall-clock claim is ever needed, it belongs in the JMH
harness under `benchmark/`, not in ScalaTest.

### 6.1 Beyond the five suites

Three checks were run to make sure the suites mean what the document says they
mean, rather than only that they pass in one configuration:

- **Whole test task, JVM.** `oregano/test` in the merged tree: **354 tests, 0 failed**, 1 canceled
  (runtime staging, disabled unless `-Doregano.staging=1`), 1 ignored, 0 pending.
  Three runs back to back produce that line, but that is *not* evidence the suite is
  non-flaky: the property suites draw a fresh ScalaCheck seed each run, so a repeated
  green line means the seeds of those three runs were benign. CI has since found three
  genuine defects and four java-oracle divergences that local runs had not; see §9.
- **The shared suites on Scala.js.** `oreganoJS/test` runs **143 tests, 0 failed** -- everything
  that does not compare against java, which is excluded for the port reasons above.
- **Generator productivity.** 2,000 of 2,000 sampled patterns compile (see §1 Domain),
  and it is now a test rather than a one-off measurement, so the figure cannot rot the
  way the previous one did.

What none of these establish: cross-*backend* agreement (JVM vs JS verdicts are
not compared to each other, only each to its own oracle), and nothing about Scala
Native beyond "the code carries no JVM-specific requirement".

## 7. What this document does not establish

Beyond the per-invariant exclusions above, the following are **not** claims of
this verification effort:

- **Correctness of `RE2Machine` in general.** It now agrees with java on 891 generated
  cases, on the Theorem 1 corpus and on the long inputs, but that is sampling, not a
  proof; the engine has had two defects found by these suites in one day (§1.1, §1.3),
  which is the honest estimate of how much its green state means. It also cannot run
  any program containing a zero-width assertion.
- **Full-stack equivalence.** The `"re".regex` macro path is now covered for
  `matches`, `matchesWithCaps`, `findPrefixOf`, `findFirstIn`, `split` and
  `unapplySeq` over a fixed corpus, with the empty-input exceptions in §1.2. Not
  covered: runtime-built patterns (`Regex.runtime`, which delegates
  to `scala.util.matching.Regex` and therefore tests Java rather than Oregano),
  arbitrary compile-time patterns beyond those 12, and the staged *linear* engine,
  which is not wired into `Regex` at all (the staging block in `macro.scala` is
  commented out).
- **Java parity wholesale.** Agreement is asserted for *full-match verdicts* over
  a subset, and capture **text** over a capture-safe subset
  (`RegexPropertyTests`). Offset-level parity holds over the generated domain but not
  in general: java's leak inside nested quantified captures is real (three witnesses
  reproduced), and these suites must not be "fixed" into hiding it.
- **Unicode.** The generator is ASCII, and two boundaries are pinned rather than
  merely described: the engines read a `CharSequence` one UTF-16 code unit at a time
  while java reads one *code point*, so `.` on `"😀"` is `false` in Oregano and `true`
  in java; and `\p{…}` covers java's thirteen POSIX names only (`Alpha`, `Digit`,
  `Space`, …), so `\p{L}` — a general category java accepts — is a compile-time error
  here. Surrogate pairs, `Pattern`'s
  `AllSet = [0, 0x1ffff]`, case folding (explicitly TODO in `Inst.matchRune`) and
  code points above the BMP are untested here.
- **Zero-width assertions in the macro.** The parser implements `^ $ \b \B \A \z \Z`, and
  `BacktrackVM`, `CPSMatcher` and `RE2Machine` evaluate them. The macro's codegen still refuses
  to expand a program containing one (`Unsupported op: EMPTY_WIDTH`, a compile-time abort), so
  an anchored pattern through `"re".regex` does not compile rather than matching without the
  assertion. The macro path is not verified here: the suites check the engines that implement
  the assertions; the `MULTILINE`/`DOTALL` flag machinery around them is not implemented at all.
- **Backreferences, lookaround, atomic groups, possessive quantifiers.** Same:
  absent from the front end. Lazy quantifiers are **implemented** (§9.10); two shapes java
  rejects are still accepted here (`a**`, `[a-\d]`), pinned in `ParserDifferential`.
- **Thread-safety / concurrency.** See invariant 3.
- **Performance in general.** Only invariant 4 makes a performance claim, and only for
  the linear engine's *work* on six patterns — not for time, allocation or throughput.
- **Memory/stack bounds.** `EngineStackRobustnessTests` covers the CPS stack
  limit separately; the allocation claims in `docs/backoffs-completeness.md` are
  JMH/GC-profiler measurements, not assertions in this suite.

## 8. The proofs in a theorem solver

`formal/` is a separate Lean 4 project (no Mathlib) that turns Theorem 1 of
`backoffs-completeness.md` into theorems. `lake build` is green and `Check.lean` prints
what each one rests on: `propext` and `Quot.sound` for the two logical results, no
axioms at all for the two computational ones, and no `sorry` anywhere.

| theorem | what it says |
|---|---|
| `Basic.cps_iff` | sufficiency: the greedy loop succeeds iff some number of iterations lands where the continuation accepts |
| `Basic.positions_are_progression` | the reachable positions are `start, start+w, start+2w, …` |
| `Necessity.backoffs_misses` / `cps_finds` | on an ambiguous body the chain misses and CPS finds |
| `Necessity.fuel_cannot_help` | more fuel cannot repair the chain |
| `Necessity.backoffs_incomplete` | necessity, as a machine-checked counterexample |

The model is about *positions*: a body is a function of fixed width `w`, which is the
theorem's hypothesis (unambiguity is the fact that it is a function). Characters,
frames, allocation and the instruction set are outside it — that is what the five
suites check, against `java.util.regex` where an oracle exists. Theorem 2 is not
formalised: it quantifies over *any* complete mechanism and needs a cost model of
matching, which the document itself presents as an argument rather than a proof.

The two halves fail in different ways. A model-checked proof cannot see an engine that
mis-parses `\Q…\E?`; a differential suite cannot see a theorem that is true of the
model and false of the engine. `formal/README.md` states the boundary explicitly.

## 9. What the later performance and parity work found

Everything above was written for the five invariants. The sections below were added afterwards, when the bench and the differential tests started finding things the invariants do not cover -- each one is a limit of the *oracle* or a defect that the suites did not catch on the first pass.

### 9.1 Anchors: `\b` is ASCII-word, and java's is not version-stable

`\b`/`\B` agree with `java.util.regex` on every ASCII input. They cannot be compared on a
non-ASCII letter at all: java asks `Character.isLetterOrDigit`, and its answer for `é` changed
between the JDKs this repo builds on -- temurin 11 says `\b` matches in `"é"`, temurin 21 says it
does not. The parity corpus therefore contains no non-ASCII input, and `AnchorParityTests` pins
*our* answer instead: a word character is `[A-Za-z0-9_]`, as in RE2, so `\b` does not match in
`"é"` and `\B` does. This is the same class of limitation as the code-unit/code-point note in
§7, but it is worth its own entry because the oracle is the thing that moves.

### 9.2 Nested captures inside a repetition: java's inner span is leftover state

`(([abc]))+\H` on `"cb"`: java reports group 1 at `(0,1)` and group 2 at `(1,2)` -- the inner
span lies *outside* its own parent's, because when the repetition's last attempt fails java leaves
the inner group holding the span from the abandoned attempt. This engine keeps our spans inside
their parent (`CaptureSanityProperties` asserts it), so the two cannot agree on that shape, and
the capture-parity property test excludes patterns of the form "capture inside a capture inside a
repetition" by inspecting the AST. Found on temurin 17 in CI, not locally.

### 9.3 java's own spans can be inconsistent; compare only where they are not

The capture-parity property now compares a group's span to java's only when java's answer is
consistent with its parent group: the child's span must be unset or lie inside the parent's. Two
CI runs found shapes where it is not -- `(([abc]))+\H` on `"cb"` (child outside parent) and
`([\u0000]*)(([bc]))*[\u0000-c]` on `"c"` (child set, parent unset) -- both consequences of java
retaining an inner group's span from a repetition iteration it then abandoned. Where java disagrees
with itself the test asserts only that our spans are well formed, which is the invariant we own.

### 9.4 `find` stopped scanning when the budget ran out at one position

CI found it on temurin 17 (the property suites draw a fresh ScalaCheck seed, so it was chance that
it surfaced there and not here): `((?:[bc]*)+)+\u0000{2}|\Z` over `"cccb"` -- java matches empty at
`(4,4)`, `BacktrackVM.find` said no match at all.

Two faults, both in the same short function:

1. the Pike VM was preferred whenever it did not *throw*, and for that program it returned
   `false` rather than throwing -- a wrong answer, silently. The choice is now made from the
   program (`hasEmptyWidth`), not from an exception;
2. the `BudgetExceeded` handler was `return run(...)`, i.e. it returned the verdict for the *one
   start position* that blew the budget. Position 0 is exponential here, the `\Z` branch only
   matches at 4, so the scan never got there. It now continues scanning.

`RuntimeEngineTests` pins the shape with `$` in place of `\Z` (same path, no unicode escape), and
JVM 354 / JS 143 are green.

### 9.5 `find` with captures: 179 span comparisons

The unanchored Pike VM pass replaced one anchored run per start position, and it is what
`findFirstIn` and `split` use through `Regex.runtimeEngine`. `RuntimeEngineTests` compares
`unapplySeq`, which goes through `matches`; nothing compared the spans of a *find*, where the
winning start position and the capture array have to agree with each other. `FindCaptureDifferential`
does, over ten patterns and every string of length 0-4 on `{a,b}`, on both engines: **179
comparisons agreed with java**. Groups inside a repetition are skipped for the reason in §9.6.

### 9.6 `split`: runtime, staged and lazy separators, and the rules they pin

`split` was wrong three times during integration -- trailing empties, the empty input, the limit
argument -- and each time it was fixed against the example that exposed it. `SplitDifferential`
compares the separators against every string of length 0-4 over `{a,b}` (**403** runtime cases over
the 13 patterns Oregano's parser accepts, plus 186 on the staged path), including the three that a
naive implementation gets wrong:

- a zero-width match at the start never yields a leading empty string (`"\b"`, `"^"`);
- with the default limit, trailing empties are removed, but a single empty string stays `[""]`;
- when every piece is empty, the result is the empty array, not one empty string.

The runtime path is `Regex.runtimeEngine`; `Regex.runtime` is `scala.util.matching.Regex` and would
have tested the JDK, not Oregano. The empty pattern is the one parser exclusion. Lazy separators add
**465** runtime cases and 186 staged cases.

That last group found a real bug: `runtimeEngine.split("")` dropped the only empty field when the
separator matched empty at 0, returning `[]` where java returns `[""]`. The macro already had the
empty-input special case; the runtime engine now does too.

All agree with java. The API has no `split(CharSequence, Int)`, so java's other limit rules are not
observable here; that is stated in the suite rather than left as a gap in the corpus.

### 9.7 java hoists anchors

`(\A|z){2}` over `"z"`: java says no match, this engine and `python3 -c "re.fullmatch(...)"`
both match (`\A` fills the first iteration, `z` the second). java hoists `Begin` out of the group
and then rejects the combination. It is the same category as `\b` on `"é"` -- java-specific anchor
semantics -- so the parity property excludes an assertion inside a repetition and `AnchorParityTests`
pins the case with all three answers asserted, java's included, so a JDK change is noticed.

This one is worth naming because it was mistaken for a regression: it appeared on the run where an
unrelated `isLinearlySearchable` change was in the tree, and the change was dropped on the strength
of one green re-run. It reproduces on a clean tree.

### 9.8 A group inside a repetition

`([c]?([ab])*)+` over `"bca"`: java reports group 2 as `"b"`, python's `re` and this engine both
say `"a"` -- the last iteration, which is what the pattern means. Three witnesses now
(`(([abc]))+\H`, `([\u0000]*)(([bc]))*[\u0000-c]`, `([c]?([ab])*)+`), all java retaining an inner
span from an iteration it then abandoned or superseded, so the capture-parity property no longer
compares the span of a group *inside* a repetition to java at all. Verdicts, group 0 and
non-nested groups are still compared, and `CaptureSanityProperties` covers well-formedness for
every group.

### 9.9 Performance: what the bench found, and what it kept getting wrong

Four measurements that changed code, all from `docs/find-pathology.md` and the probes beside it:

- **`(.*)*b` find was 28 ms, and 100x of it was the delegation.** The generated
  `findFirstIn` spliced `Regex.runtimeEngine(pattern)` *inside* its lambda, so every call
  re-parsed and re-compiled the pattern to run a 0.09 ms search. One `lazy val rt`: 28 ms -> 0.32 ms.
- **`ProgramCompiler.compileRegexp("(.*)*b")` was 20-28 ms** for a nine-instruction program, because
  `Prefilter.analyse` materialised every character class into a `Set` before asking whether it was
  too big, and `.` is the whole BMP (65 536 insertions, up to three times per analysis). Counting
  ranges first: 0.6 ms.
- **`find` stopped scanning when the budget ran out** at one start position (§9.4) -- a wrong
  answer, not a slow one.
- **A `.` loop body is not staged any more**, because the staged search repeats one attempt per
  start position and `.` consumes the terminator, so each attempt runs to the end. Class bodies are
  linear (`ClassLoopFindProbe`): the exclusion is narrow on purpose.

The bench itself was wrong more often than the engine: a single timing called best-of-three, a
budget checked *after* an uninterruptible call, a warm-up outside the guard that hung a run and then
blocked the next one on the build lock, a method value that rebuilt its `Regex` per call, and a
"literal present" family whose literal the pattern never used. Each is written up where it was
found; the habit that caught them was printing what the engine returns before concluding anything.

## 10. What is left

Nothing on this branch is red: 354 tests on the JVM, 143 on JS, Native compiling and testing in CI,
and every known divergence is pinned by a test that fails if the pin stops being accurate. The
remaining items are features rather than finishing work, in the order I would take them:

1. ~~**Lazy quantifiers.**~~ Done (§9.10): `Regex.Lazy`, `Pattern.Rep0.lazyQ`, `LOOP_LAZY`, and
   `LazyParity`'s 1260 runtime + 315 staged comparisons, 1260 prefixes and 1260 full-match capture sets, plus `LazyModelCases`' 61,209 model-suggested
   cases. `docs/lazy-quantifiers.md` keeps the design record.
2. **`matchesWithCaps` when the linear engine cannot report spans.** §4b's budgeted fallback covers
   matching, not this one call; the measurement is in `CapsBudgetProbe` and the wording in §4b is
   still the honest "unbounded in exactly one case".
3. **Backreferences, lookaround, atomic and possessive groups.** Absent from the front end. Lazy
   quantifiers are in front of these because they need no new matching power, only a different order.

### 9.10 Lazy quantifiers: 1260 runtime, 315 staged, prefixes and full captures

`a*?`, `a+?`, `a??`, `a{2,3}?` are implemented rather than rejected (`docs/lazy-quantifiers.md`).
Four things made it less mechanical than it looks:

- **Laziness is queue order, not a different program.** `LOOP_LAZY` keeps `LOOP`'s convention
  (`out` = body, `arg` = exit); only which one the engine tries first changes. `ProgramCompiler`
  had a `nongreedy` branch that swapped the fields instead, which would have made
  `isLinearlySearchable`, `bodyNeedsRecursivePath` and the staged codegen all read the exit as the
  body. Both branches now emit the same layout.
- **Not every lazy form is a loop.** `x??` and every optional copy of `x{n,m}?` are exit-first
  `Alt`s, which the staged codegen already orders correctly; only `x*?`, `x+?` and `x{n,}?` need
  the opcode. Refusing all laziness on the fast path would have been needless delegation, and the
  first version of the predicate test asserted exactly that mistake.
- **The empty-body guard is the same guard.** `loopEntry(id) == pos` already meant "the body ran
  here and consumed nothing"; a lazy loop only changes which branch is the alternative.
- **Verdicts prove nothing.** `a*?` and `a*` both *match* `"aaa"`, and `a*?b` finds `(0,4)` on
  `"aaab"` exactly as `a*b` does, because laziness does not move the start position. `LazyParity`
  therefore compares find extents and capture spans, not just `matches`, over every input of
  length 0-5 for twenty patterns, on both engines and on five staged patterns. It also compares
  `findPrefixOf` and `matchesWithCaps` over the same corpus (1260 comparisons each); those use the
  runtime engine explicitly, because `Regex.runtime` is the JDK-backed fallback.

### 9.11 A large counted repetition could not be lowered, and the fallback hung

`a{0,2000}b` is expanded by `PatternBuilder` into 6000 instructions: a chain of ALTs and NOPs.
`RE2Machine.add` wrote its epsilon closure recursively, and that chain overflowed the JVM stack.
`re2FindCaps` caught the `Throwable` and returned "could not lower", so `Regex.runtimeEngine` fell
back to `CPSMatcher`, which starts a fresh matcher at each position. On `"a"*256 + "b"` the call did
not finish in 90 s. The same failure exists for the **greedy** `a{0,2000}b`; it is not a lazy bug.

`add` is now iterative above 512 instructions (`IterativeAddTests` proves those programs take that
branch by checking `prog.numInst > 512`). The recursive form is retained below the threshold,
where it measured slightly faster, with the same traversal order, queue order and capture
save/restore; `IterativeAddParity` compares 304 large-pattern cases against java, including the
capture that wraps the whole repetition, and `RepLoweringProbe` confirms both `a{0,2000}b` and
`a{0,2000}?b` now lower and return the right extent.

The remaining cost is explicit rather than hidden: `a{0,2000}?b` takes 20-170 ms in the Pike VM on
inputs of 256-4096 a's, because 6000 states per position are visited. The `X.regex` column in
`LazyPerfProbe` is the JDK fallback for a pattern the macro refuses to stage, not an Oregano fast
path.

### 9.12 What the model-suggested lazy corpus found

Kimi, Ergo and Hy4 were each asked for patterns most likely to expose a lazy implementation bug;
their union was 58 patterns, of which Oregano can parse 56 (the two empty-alternative forms are a
pre-existing parser limitation). `LazyModelCases` runs each on every input of length 0-6 over
`{a,b,c}`, plus the exact cases the models proposed: **61,209 comparisons with no disagreement** on
verdict, `find` extent and every capture span the oracle can be trusted with.

One case needed the oracle rule rather than an engine change: `(a*?){2}b` on `"ab"` gives group 1
as `(0,1)` in Oregano, PCRE, Perl, Ruby, Python and JavaScript, but java gives `(1,1)`. It is the
same repeated-capture case as §9.7, except the counted repetition is expanded into copies, so the
nested-in-`Rep0` check cannot see it. `LazyModelCases` therefore compares group 0 only for any
pattern containing `{`, and keeps the finding here rather than "fixing" the engine toward an
outlier.

### 9.13 The loop table gave every lazy loop the same id

`Prog.loopTable` assigned ids only to `InstOp.LOOP`. Lazy loops compiled to `LOOP_LAZY` were
therefore left with id 0 -- all of them, in every program. `BacktrackVM.run` keeps one
`loopEntry(id)` per loop to detect a body that matched empty at the current position, so an inner
lazy loop's entry made an outer lazy loop at that same position take its exit. For
`(a*?b*?)*?b` on `"aaabbb"` the backtracker returned false while java, the Pike VM and the CPS
matcher all accepted the full match.

The table now counts `LOOP` and `LOOP_LAZY`, and `ProgAnalysis` treats a lazy loop as the same
two-edge CFG node for `loopSafety` / `successors`. `LoopLazyTableTests` pins the distinct ids and
the three engines' verdicts on the witness; `LazyModelCases` now drives `Regex.runtimeEngine`
rather than the JDK-backed `Regex.runtime`, and its 61,209 cases cover the full `matches` and
`findFirstIn` paths as well as the two direct engines.

A second lazy-loop defect was then found in the backtracking alternative itself. Taking the lazy
body alternative restored the *previous* `loopEntry`, so a body that returned empty did not trip
the `entry == pos` guard and was entered again indefinitely. `^(a*?)*?b$` on `"ab"` (java: true)
did not finish, and `^(a*?b*?)*?$` on `"aaabbb"` reached the unbudgeted empty-width fallback.
The body alternative now restores the entry to the position it is being re-entered at, so an empty
body forces the exit. Both cases are pinned in `LoopLazyTableTests` and finish. The restoration
alone was not enough: a stale entry left by a failed `ALT` branch could make a lazy loop skip a
body it had never tried on the current path, and `^(a*?|b)*?b$` on `"aab"` returned false where
java returns true. `BacktrackVM.run` therefore trails every `loopEntry` write and rewinds the
trail to the mark stored in each choice point on backtracking. `LoopLazyTableTests` pins that
counterexample too.

`RE2Machine` now also evaluates `EMPTY_WIDTH` in its epsilon closure, so `BacktrackVM` can hand assertion
programs to the Pike VM instead of running them unbudgeted; the remaining unbounded path is only
for an instruction the Pike VM cannot lower at all. `LoopLazyTableTests` additionally compares
`RE2Machine.matches`/`find` against java for `^ $ \A \z \b \B`; the JVM-only `LazyParity`
adds the `\Z` find (the JS/Native java ports do not accept `\Z`). `find(input, startAt)` now
seeds start threads in the original input from an absolute offset rather than slicing it, so
assertions and captures keep their context; `LoopLazyTableTests` pins `^` and `\b` from a
nonzero offset. The budgeted CPS fallback now also hands assertion programs to the Pike VM:
`linearMatch` uses `RE2Machine.matchesPrefix` for `lookingAt`, and `matchesWithCapsBudget`
forces a one-step handoff in `LoopLazyTableTests`. The old unbudgeted CPS assertion path is
gone.

`AnchorLazyParity` adds 119 lazy/assertion patterns over inputs of length 0–6 on
`{a,b,\n}` plus CR/NEL/LS/PS cases: 131,376 comparisons each for full match, group-0
captures, unanchored find and `lookingAt`. The corpus includes Ergo-suggested `.`, class-atom and bounded
lazy shapes, and newline-sensitive `$`/`\Z`/`\z` cases; no Java disagreement.

A Pike queue-order edge was found while extending the corpus: a greedy loop with a nullable
body can order its exit after a lower-priority consuming path. `(a*?)*` on `"a"` returned
`(0,1)` instead of Java/Python's `(0,0)`, and `(a|b*?)*` on `"ab"` returned `"ab"` (Python and
JavaScript agree with Pike) where java's leftmost match is `"a"`. The latter is a java-vs-PCRE
semantic divergence, not an engine defect; `Prog.hasGuardedGreedyLoop` identifies the shape via
`ProgAnalysis.loopSafety`, and `re2FindCaps`, runtime `split`, and `prefixCaps` use the
Java-priority CPS matcher for it. Full-match verdict and captures remain on the Pike VM.
`AnchorLazyParity`, `SplitDifferential` and `LoopLazyTableTests` pin the behaviour.

`benchmark/.../LinearFallbackProbe` measures the remaining Pike fallbacks on the catastrophic
`(a+)+b` / `"a" * n + "c"` shape: prefix captures 0.277/0.394/0.652 ms, split 0.065/0.121/0.296
ms and find 0.054/0.117/0.293 ms at n=256/1024/4096, linear rather than exponential.

Dot now follows java's default line terminators: `Pattern.javaDotSet` excludes LF, CR, NEL,
LS and PS, `ProgramCompiler` recognises that exact range set as `RUNE_ANY_NOT_NL`, and the Pike
step rejects EOF (`rune == -1`) for every consuming opcode. Explicit `[^\n]` stays a generic
class and keeps its old meaning. `JavaParityMatrixTests` now has only the possessive `a*+`
family in `knownDivergences`; the previous `dot .` divergence is gone.
`SplitDifferential` also checks 98 dot/line-terminator splits, including the staged `.` path.
The staged backtracking matcher had rejected the `RUNE_ANY_NOT_NL` opcode, so `.regex` did not
compile; it now accepts every rune opcode and staged dot matches Java.

`benchmark/.../BacktrackTrailProbe` compares direct `BacktrackVM.matches` on the current tree
with the pre-trail `bfe2e9d`, best of 7 after warm-up on the same pinned core. Loop-free
`abcdef`, greedy `a*b`, `(a|b)*c`, `(a*?b*?)*?b` and `(a*?|b)*?b` over inputs of 256, 1024 and
4096 chars all stayed within run-to-run noise (for example lazy at 1024: 0.794 ms before, 0.774
ms after; greedy at 4096: 0.956 before, 0.988 after). The trail is not a measurable regression
on these paths; the probe asserts each verdict before timing it.
