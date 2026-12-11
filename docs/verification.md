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
executed (§6.1). The `NativePlatform` target exists in `build.sbt` but no clang
toolchain is installed on the build box, so it was **not** run: "platform
independent" is a property of the source, not a measured result for Native. The shared generator lives in
`oregano/shared/src/test/scala/oregano/internal/InvariantGenerators.scala`.

## Conventions used throughout

- **Full match only.** "Matches" always means *anchored at both ends*, i.e.
  `java.util.regex.Matcher.matches`, `CPSMatcher.matches`, `BacktrackVM.matches`
  and `RE2Machine.matches` with `anchorEnd = true`. Prefix/`find` semantics are
  covered in two places: §1 check 5 runs `CPSMatcher.find` against java's
  `lookingAt` over the generated domain, and §1 check 4 runs `findPrefixOf` /
  `findFirstIn` through the public macro API on a fixed corpus.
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

There is **no** stated sub-domain on which `RE2Machine` agrees. An earlier version
of this document narrowed the claim to alternation-free patterns
(`RE2Machine(prog).matches(s) == java.util.regex.Pattern.matches(re, s)` when `re`
contains no `|`); that narrowing is false and has been withdrawn — see §1.1. The
full four-engine statement is **violated** by `RE2Machine` and is kept as an
executable `pendingUntilFixed` check rather than deleted, so it turns red the moment
anyone "fixes" the suite without fixing the engine, and turns green (as a reminder
to un-pend it) once the engine is fixed.

**Check.** `EngineAgreementProperties` (`oregano/jvm/src/test`) — thirteen tests, of
which nine are green and four are `pendingUntilFixed`:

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
   `RE2Machine` also runs on these cases, but as a smoke check on inputs whose
   `MATCH` is only reachable at EOF — not as an agreement claim (§1.1). A *generated* wide-input ladder was
   tried first and removed: random patterns such as `((a*)*)*b` make the backtracking
   engines — and `java.util.regex` itself — exponential, so it hung for over twelve
   minutes of CPU. Measured on this box, `BacktrackVM` on `((a*)*)*b` costs 10 ms at
   n = 8, 90 ms at n = 10, 486 ms at n = 14 and 1.4 s at n = 15 — roughly ×3 per extra
   character, so a 16-character draw is already seconds and one more nesting level is
   minutes. Deep-iteration coverage instead comes from invariant 5, which
   enumerates every string up to length 8 for its 17 families.
3. **Green.** Capture-offset parity with java outside the leak — see invariant 2.
4. **Green.** Full stack through the public `"re".regex` macro: 12 fixed cases
   checking verdict, capture offsets, `findPrefixOf`, `findFirstIn` and `split`
   against java, plus 5 `unapplySeq` cases (nulls included). This is the check that
   found §1.2.
5. **Green.** Search semantics: `CPSMatcher.find` versus java's `Matcher.find` over the
   same 1,000 generated cases. This is *not* `findPrefixOf` — `CPSMatcher.find` tries
   every start position, so java's `find` is its oracle; `findPrefixOf` is checked
   separately through the macro path in check 4, where `lookingAt` is the oracle.
6. **Green.** `split` on 14 fixed cases, including separators that can match the
   empty string and empty fields at both ends.
7. **Green.** `unapplySeq` versus `Matcher.group(i)`.
8. **`pendingUntilFixed`.** Two minimal counterexamples: `a|ab` on `"ab"` (the
   alternation shape) and `b*(([b][a]))*` on `"ba"` (no alternation at all).
9. **`pendingUntilFixed`.** `RE2Machine` versus java over the whole generated
   domain, including `|`.
10. **`pendingUntilFixed`.** `findFirstIn("")` — §1.2.
11. **`pendingUntilFixed`.** `split("")` — §1.2, same root cause.

There is deliberately no green "RE2Machine agrees" property in this suite. One
existed — restricted to alternation-free patterns — and it went red with
`b*(([b][a]))*` on `"ba"`, which is why §1b has been withdrawn rather than
narrowed. Removing a check is normally the wrong move under this project's rules;
here the check asserted something false, and keeping it green would have required
excluding exactly the cases that matter. The violation stays executable in checks 8
and 9, so the defect cannot be closed by deleting the test: fixing the engine turns
them green, and they must then be un-pended to become enforcement.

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

**Exclusions.** Lazy quantifiers (`a*?`, `a+?`, `a??`, `{n,m}?`) are outside the
domain: Oregano has no laziness, and the parser now *rejects* them rather than
reading them as the greedy `(a*)?`, because that reading accepts more strings than
java's lazy form (`a+?b` would match `"b"`, which java rejects). Lookaround,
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

**The guard in the source does not cover the cut.** In `RE2Machine.step`
(`RE2Machine.scala:175-179`) the `if (anchorEnd && rune == -1 || !anchorEnd) then`
and the four statements after it all sit at column 24. In Scala 3 that makes the
`then` body exactly the *first* of them (`t.cap(1) = pos`) — verified on Scala
3.7.4 with the three-line reduction `if false then / x = 1 / x = 2 / x = 3`, where
only `2` and `3` execute — so `Array.copy(t.cap, 0, matchcap, 0, ncap)`,
`matchedHere = true` and `free(runq, j + 1)` are **outside** the guard and run on
every `MATCH` thread. That predicts exactly what is observed at a mid-input
`MATCH`: the queue is emptied (cut fires, so a lower-priority thread that could
still reach EOF is discarded) and `matchcap(1)` is left at `-1`, because the
`Array.copy` happens but the slot it copies was never written — the thread's cap
still holds the `-1` it was created with. At EOF the `if` fires first, so
`matchcap` *is* written. Any fix must brace the guard around the `matchcap` write
**and** the cut; adding a `rune == -1` condition to the existing `if` alone changes
nothing, because the cut — not the recording — is what loses the match.
The same shape appears with
`[c]|[abc]*` on `"ca"` and `a[b]|abc` on `"abc"`.

**The `|` is not the trigger.** A 500-case sample initially suggested otherwise: 3
of 139 cases containing `|` mismatched and 0 of 361 alternation-free cases did, and
the structural argument seemed to confirm it — a greedy loop appends its exit after
its body, so `MATCH` should sit last in the queue and the cut should find nothing
behind it. That argument is wrong. The suite's alternation-free property later
produced `b*(([b][a]))*` on `"ba"`: java `true`, `RE2Machine` `false`. Trace: at
position 0 the `b*` body thread is appended first, then `b*`'s *exit* expands the
outer `(([b][a]))*`, whose body `[b]` and whose exit chain follow — so `MATCH` lands
at queue index 2 — while the thread that consumes `"a"` (the `[a]` half of the group
body, reached by the loop's second rune) is appended at index 3. At position 1 the
`MATCH` at index 2 is cut together with everything behind it, including the only
thread that can reach the end of the input. An outer loop's exit chain is expanded
while inner-loop body threads are still being appended, which is enough to put
`MATCH` ahead of a live thread without any alternation.

So the trigger is structural, as stated below, but it is not confined to any
syntactic class: the four known counterexamples are `a|ab` on `"ab"`,
`[c]|[abc]*` on `"ca"`, `a[b]|abc` on `"abc"` (alternation) and `b*(([b][a]))*` on
`"ba"` (nested loops). All are false negatives (`re2=false`, `java=true`); no false
positive has been observed.

The precise trigger is the queue cut itself: a `MATCH` thread popped at a non-final
position while live lower-priority threads remain behind it in the same queue. Since
at least two unrelated constructs reach that ordering, there is no syntactic
sub-domain to carve out for an agreement claim, and §1b is withdrawn rather than
narrowed (§1). The sample that showed 0 of 361 was too weak: it sampled 300 cases
per run against a generator whose nested-loop shapes appear only a few times per
thousand draws.

**Scope and status.** `RE2Machine` is only used by the benchmarks and the
`RuntimeLinearMatcherTests_*` suite (fixed patterns whose `MATCH` is reachable
only at EOF), so nothing in the production `Regex` path depends on it — but the
"linear engine agrees with the others" claim is false as stated until this is
fixed. The fix is local: in `RE2Machine.step`, gate the queue cut (and the
`matchcap` write) on the accepted-match condition `rune == -1` rather than on
reaching `MATCH`. It is **not** applied here: this unit is tests and documentation
only. The two `pendingUntilFixed` checks in `EngineAgreementProperties` carry the
counterexamples; removing the `pendingUntilFixed` call once the engine is fixed
turns them into enforcement.

### 1.2 Known violation: `findFirstIn` finds nothing in the empty input

**Invariant violated.** The public façade agrees with java on `matches`,
`matchesWithCaps`, `findPrefixOf` and `findFirstIn` for 12 fixed cases — **except**
on the empty input:

```
" .* ".regex.findFirstIn("")  ==  None       java.util.regex.Matcher.find("") == Some("")
" a* ".regex.findFirstIn("")  ==  None       same
```

**Mechanism.** `macro.scala:76-85` generates

```scala
val len = source.length
var pos = 0
while (pos < len) { ... prefixFind(pos, source) ... pos += 1 }
None
```

so with `len == 0` the body never runs and *no* pattern is reported, including the
ones that match the empty string. `findPrefixOf` is unaffected: it calls the
prefix finder at position 0 without a loop, and correctly returns `Some("")`. For
non-empty inputs the loop does try every start position and zero-width matches are
found, which is why this stays invisible until the input is empty. The fix is one
character — `while (pos <= len)` — and is **not** applied here (tests and
documentation only). A `pendingUntilFixed` check in `EngineAgreementProperties`
carries it. `split` shares the root cause: `",".regex.split("")` returns an empty
array where java returns a single empty field, and that too is pinned. Splitting a
*non-empty* input agrees with `java.util.regex.Pattern.split` on all 14 fixed
cases tried, including leading and trailing empty fields and separators that can
match the empty string (`a*`, `[abc]*`, `.`, `b*` — where java's rule is to advance
one character past a zero-width match and then drop trailing empty fields). The
empty input is the *only* divergence found across verdicts, captures, prefix, find,
split and `unapplySeq`.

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

*Well-formedness* — `CaptureSanityProperties` (`oregano/shared/src/test`), 300
generated cases; (1)–(4) in one property, (5) in a second. No java involved, so
this runs on the JVM, Scala.js and Scala Native.

*Offset parity* — `EngineAgreementProperties` (`oregano/jvm/src/test`), the same
generator restricted to patterns in which **no capturing group is quantified**
(`(...)*`, `(...)+` excluded; detected syntactically as `)` followed by `*`/`+`,
which is exact because the generated classes hold letters only). For 1,000 generated
cases it asserts the strong form of the statement: not merely that the spans are
sane, but that `arr(2i), arr(2i+1)` equals `java.Matcher.start(i), end(i)` for every
group `i`, with unset groups on both sides (`java` throws `IllegalStateException`
for an unmatched group; Oregano reports `-1, -1`). This is where invariant 2 makes
a *parity* claim rather than a sanity one, and the restriction is the precise
boundary of that claim.

Clause (5) is worth stating explicitly rather than treating as a nicety: a
capture is written between its own entry and exit, so a correct rollback makes
the winning match's spans laminar. The one well-known regex engine behaviour that
violates it is Java/PCRE's *capture leak on quantifier backtracking*
(`docs/capture-semantics.md`), which Oregano deliberately does not copy. Clause
(5) is therefore the executable form of that design decision, and it would flag
any future "bug-for-bug compatibility" patch that reintroduced the leak.

**Domain.** As invariant 1 (same generator, including patterns where a capturing
group sits inside a quantified subexpression — the region where Java's leak
lives and where Oregano's rollback is load-bearing). For offset parity, the same
generator minus quantified capturing groups.

**Exclusions.** Inside a quantified capturing group the offsets legitimately
differ from java (the leak), so offset parity stops at that boundary — the
sanity clauses still apply there, and clause (5) is what rules the leak out.
Text-level parity is asserted separately by `RegexPropertyTests`
(`genCaptureSafeRegex`) and offset-wise on wart-free fixed patterns by
`StagedProgCaptureDifferentialTests`. `BacktrackVM` has no capture support at all
(boolean only), so it contributes nothing here. The linear engine's
`matchcap`/`submatches` are not checked for span sanity or parity — only its
verdict is (invariants 1 and 4), and §1.1 means its capture buffer is not to be
trusted anyway. Captures from `Regex`'s public `matchesWithCaps` path are covered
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

**Statement.** For the canonical catastrophic-backtracking shapes, the
Pike/Thompson engine runs in time linear in the input length:

```
t(2n) <= 8 · t(n)      and      t(n) <= 2 s       for n ∈ {1000, 2000, 4000}
```

**Check.** `LinearScalingProperties` (`oregano/jvm/src/test`). Six patterns on
`"a" * n`: `(a*)*b`, `(a|aa)*c`, `(a+)+b`, `(a|a)*b`, plus `(a|[ab])*c` and `.*b`,
so that the rune test's spelling (class membership, class inside an alternation,
wildcard) varies alongside the shape — linearity should depend on `prog.numInst`,
not on how a character test is written. Each case first asserts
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

**Domain.** Six patterns × three lengths, on the build box, single-threaded,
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

One interaction with §1.1 is worth ruling out explicitly: the queue-cut defect
cannot shorten the runs being timed. `matchcap(1)` can only be written where
`MATCH` is reached, and every one of the six patterns requires a `b` or a `c`
before `MATCH`; the inputs are all `"a" * n`, so no thread ever reaches `MATCH`
and the simulation necessarily sweeps every position. The measurement is therefore
of the full linear scan, not of an early bail-out caused by the defect.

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
tie-break above); capture **slots** are not, because both engines are Oregano
engines and share the deliberate divergence from Java's capture leak — comparing
them to java there would assert the wart. Non-greedy `*?`/`+?`, bounded repetition, atomic/possessive groups (Avenue C
in `docs/backoffs-completeness.md`) and the widened-regime avenues A/B are future
work, not covered: they do not exist in the current router or parser. Nothing
here measures performance — "Backoffs is complete on this regime" is a
correctness claim; "Backoffs is faster than CPS" is a separate, benchmarked one.

## 6. Results

Run on one core (`taskset -c 0`), JDK 21, `-Xmx1200m`; the five suites together
take ~5–7 s of test time (16 tests, 0 failures, 4 pending). "pending" =
`pendingUntilFixed`, i.e. the check currently
fails and is expected to (it becomes a failure the moment it stops failing).

| # | invariant | suite | cases | result |
|---|---|---|---:|---|
| 1a | `BacktrackVM` = `CPSMatcher` = java on full match | `EngineAgreementProperties` | 1,000 + 8 long | **pass** |
| 1b | `RE2Machine` vs java, full generated domain | `EngineAgreementProperties` | 1,000 | **VIOLATED** (§1.1); pending check |
| 1c | `RE2Machine` counterexamples pinned individually | `EngineAgreementProperties` | 2 minimal cases | **VIOLATED** (§1.1); pending check |
| 1d | public `String.regex` macro = java (verdict, offsets, `findPrefixOf`, `findFirstIn`) | `EngineAgreementProperties` | 12 fixed cases | **pass** |
| 1e | the same on the empty input | `EngineAgreementProperties` | 2 patterns | **VIOLATED** (§1.2); pending check |
| 1f | `split` = java, incl. zero-width separators | `EngineAgreementProperties` | 14 fixed cases | **pass** |
| 1g | `split` on the empty input | `EngineAgreementProperties` | 1 case | **VIOLATED** (§1.2); pending check |
| 1h | `unapplySeq` = java groups, nulls included | `EngineAgreementProperties` | 5 fixed cases | **pass** |
| 1i | search (`CPSMatcher.find`) = java `find` | `EngineAgreementProperties` | 1,000 | **pass** |
| 2 | capture-span sanity, incl. laminarity | `CaptureSanityProperties` | 1,000 × 2 | **pass** |
| 2b | capture-offset parity with java (no quantified group) | `EngineAgreementProperties` | 1,000 | **pass** |
| 3 | determinism (fresh + reused artefacts) | `DeterminismProperties` | 200 × 2, 200×121, 200×121 | **pass** |
| 4 | linear scaling, `t(2n) ≤ 8·t(n)`, ≤ 2 s | `LinearScalingProperties` | 6 patterns × 3 lengths | **pass** |
| 5 | Backoffs completeness (Thm 1) | `BackoffsCompletenessProperties` | 13,548 × 2 sweeps, 17 families | **pass** |
| 5b | the same corpus against java (tie-break) | `EngineAgreementProperties` | 13,548 pairs | **pass** |

`RE2Machine` appears in the suites that pass only where it cannot reach the defect:
the 8 long cases and the `RuntimeLinearMatcherTests_*` corpora put `MATCH` at EOF,
and determinism (§3) compares the engine against *itself*, which a deterministic bug
cannot break. It has no agreement result of its own.

Invariant 4, measured (median of 3 after warm-up, µs per match; ratios ≈ 2 per
doubling, against a bound of 8):

| pattern | n = 1000 | n = 2000 | n = 4000 | t(2000)/t(1000) | t(4000)/t(2000) |
|---|---:|---:|---:|---:|---:|
| `(a*)*b` | 69.8 | 136.7 | 283.9 | 1.96 | 2.08 |
| `(a\|aa)*c` | 102.0 | 204.5 | 404.7 | 2.00 | 1.98 |
| `(a+)+b` | 116.4 | 231.5 | 466.7 | 1.99 | 2.02 |
| `(a\|a)*b` | 89.2 | 183.2 | 355.8 | 2.05 | 1.94 |
| `(a\|[ab])*c` | 89.5 | 182.1 | 364.6 | 2.03 | 2.00 |
| `.*b` | 40.2 | 80.5 | 156.2 | 2.00 | 1.94 |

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
`Guarded`, because its body `(a*)*` can match empty — its linearity at n ≤ 4000 rests on
the runtime empty-iteration guard and is a measurement, not a corollary. The table is
pinned per pattern, so a change in either the lowering or the analysis shows up here.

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

### 6.1 Beyond the five suites

Three checks were run to make sure the suites mean what the document says they
mean, rather than only that they pass in one configuration:

- **Whole test task, JVM.** `oregano/test` in the merged tree: 277 tests, 0 failed,
  1 canceled (runtime staging, disabled unless `-Doregano.staging=1`), 1 ignored,
  4 pending. The five suites coexist with the repo's existing ~135 tests
  and add a few seconds of wall-clock, dominated by invariant 5's two exhaustive
  sweeps.
- **The three shared suites on Scala.js.** `oreganoJS/testOnly` of
  `CaptureSanityProperties`, `DeterminismProperties` and
  `BackoffsCompletenessProperties`: 8 tests, 0 failed. This is evidence for the "no platform dependency" claim in the
  header, and it is the *only* evidence for it: Scala Native was not run here.
- **Generator productivity.** 2,000 of 2,000 sampled patterns compile (see §1 Domain),
  and it is now a test rather than a one-off measurement, so the figure cannot rot the
  way the previous one did.

What none of these establish: cross-*backend* agreement (JVM vs JS verdicts are
not compared to each other, only each to its own oracle), and nothing about Scala
Native beyond "the code carries no JVM-specific requirement".

## 7. What this document does not establish

Beyond the per-invariant exclusions above, the following are **not** claims of
this verification effort:

- **Correctness of `RE2Machine`.** It is *known* to be unsound for anchored full
  match whenever a `MATCH` thread is reached before the end of input with live
  threads behind it in the queue (§1.1; four counterexamples, with and without
  alternation);
  the fixed-corpus smoke result in §1 check 2 is the only agreement evidence for it,
  and it covers inputs whose `MATCH` is reachable only at EOF.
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
  (`RegexPropertyTests`). Java's capture-leak wart means offset-level parity
  inside quantified groups is impossible by design — a divergence these suites
  must not be "fixed" into hiding.
- **Unicode.** The generator is ASCII. Surrogate pairs, `Pattern`'s
  `AllSet = [0, 0x1ffff]`, case folding (explicitly TODO in `Inst.matchRune`) and
  code points above the BMP are untested here.
- **Zero-width assertions beyond `BacktrackVM` and `CPSMatcher`.** The parser now
  implements `^ $ \b \B \A \z \Z` and those two engines evaluate them. `RE2Machine`
  cannot lower them — it throws `bad inst: EMPTY_WIDTH` at match time — and the macro's
  codegen refuses to expand a program containing one (`Unsupported op: EMPTY_WIDTH`, a
  compile-time abort), so an anchored pattern through `"re".regex` does not compile
  rather than matching without the assertion. Neither of those is verified here: the
  suites check only the two engines that implement the assertions, and the
  `MULTILINE`/`DOTALL` flag machinery around them is not implemented at all.
- **Backreferences, lookaround, atomic groups, possessive quantifiers.** Same:
  absent from the front end.
- **Thread-safety / concurrency.** See invariant 3.
- **Performance in general.** Only invariant 4 makes a performance claim, and
  only for the linear engine on four patterns.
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
