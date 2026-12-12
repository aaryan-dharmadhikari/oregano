# Branch summary: `staging/integration`

Everything below is on one branch, merging nine unit branches (`u1`–`u9`) and the
verification work behind `docs/verification.md`. State at the time of writing:
**287 tests, 0 failed, 0 pending**; 10 shared tests green on Scala.js; `formal/` builds
with no `sorry`.

## What it adds

**Five invariant suites** (`oregano/*/src/test/scala/oregano/internal/`), each tied to a
claim in `docs/verification.md`:

| suite | claim |
|---|---|
| `EngineAgreementProperties` | the four engines agree with each other and with `java.util.regex` |
| `CaptureSanityProperties` | capture spans are well formed, laminar, and identical to java's outside three documented divergences |
| `DeterminismProperties` | the same input gives the same answer, and a failed call leaves no state |
| `LinearScalingProperties` | the linear engine's *work* doubles with the input, measured in queue visits |
| `BackoffsCompletenessProperties` | Theorem 1's boundary, exhaustively over 17 families |

**Six engine defects, all fixed at the root** rather than pinned:

1. `RE2Machine` cut its thread queue on every `MATCH`, mid-input matches included,
   because the accepted-match guard was unbraced. `a|ab` on `"ab"` returned `false`.
2. `RE2Machine` was not exception-safe: a `bad inst` throw left the queue populated, so
   the next call skipped the assertion and answered `false`.
3. `RE2Machine` reported `submatches = [0, -1]` for a failed match — half a span.
4. `findFirstIn` / `split` on the empty input returned nothing, because the macro
   generated `while (pos < len)`.
5. Lazy quantifiers (`a+?`) were silently parsed as greedy `(a+)?`, widening the
   language. Now rejected at parse time.
6. `\Qab\E?` let the quantifier bind to the whole quote instead of the last character.

**A Lean 4 development** (`formal/`), no Mathlib: sufficiency of Theorem 1
(`cps_iff`, `positions_are_progression`), plus a machine-checked necessity witness
(`backoffs_incomplete`) and `fuel_cannot_help`. `formal/README.md` states what is *not*
proved — necessity in general, and Theorem 2.

**Three documented capture divergences**, each pinned with both sides asserted:
java's leak on nested captures (three witnesses), the zero-width span Oregano keeps
where java unsets, and priority order under a counted repetition over a nullable body.

## What it does not do

- No ReDoS-resistance claim: the backtracking engines are exponential by construction.
- No offset parity *in general*: parity is over the generated domain, and the three
  divergences above are outside it.
- No Unicode coverage: the generator is ASCII, and case folding is still TODO in
  `Inst.matchRune`.
- No Scala Native run: no clang on the build box.
- Laziness, atomic groups, and the widened Backoffs regime are untouched.

## Verifying it

```bash
sbt oregano/test        # 287 tests, ~7 s
sbt oreganoJS/test      # shared suites, 10 tests
cd formal && lake build # Lean, no Mathlib needed; needs elan on PATH
```

`docs/verification.md` is the claim-by-claim version of this, written so that every
statement names the check that fails when it stops being true, and §7 says what is not
covered.
