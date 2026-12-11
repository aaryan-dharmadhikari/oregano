/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers.*
import oregano.internal.StagedMatchers.{stagedCPS, stagedCPSWithCaps, stagedProg, stagedProgWithCaps}

/** One pattern family for the Theorem 1 agreement sweep: the same regex compiled by
  * the staged Prog engine (Backoffs fast-path + recursive path) and by the staged
  * CPS engine (the substrate), with the alphabet and depth over which the string
  * space is enumerated exhaustively. */
private final case class BackoffsFamily(
    label: String,
    prog: CharSequence => Boolean,
    cps: CharSequence => Boolean,
    progCaps: CharSequence => Option[Array[Int]],
    cpsCaps: CharSequence => Option[Array[Int]],
    alphabet: String,
    maxLen: Int
) {
  def strings: Vector[String] = InvariantGenerators.allStrings(alphabet, maxLen)
}

/** Invariant 5 of `docs/verification.md`: **Backoffs completeness (Theorem 1)**.
  *
  * The staged Prog matcher routes a `LOOP` to the allocation-free Backoffs
  * fast-path exactly when `bodyNeedsRecursivePath` says the body is fixed-width
  * and unambiguous, and to the recursive continuation path otherwise
  * (`BacktrackingProgMatcher`). Theorem 1's claim is that this routing is
  * *invisible*: inside the completeness regime the two mechanisms must answer the
  * same, and off it the recursive path must answer as the CPS substrate does.
  *
  * So the executable form of the theorem is agreement, not a hardcoded expected
  * answer: for every string over the pattern's alphabet up to a small length,
  * `stagedProg(re)(s) == stagedCPS(re)(s)` — and likewise for capture slots, which
  * exercise the Backoffs loop's `exit` continuation and the recursive path's
  * `CAPTURE` rollback in the same pass.
  *
  * The enumeration is exhaustive rather than sampled on purpose: the two Theorem 1
  * witnesses (`(a|ab)*c` on "abc", `(b*)*bc` on "bbc") are exactly the kind of
  * off-the-greedy-chain case a random input sampler reaches by luck, and a missing
  * chain is a *correctness* bug (a missed match), not a performance issue.
  *
  * Portable: no `java.util.regex`, so this also runs on Scala.js and Native.
  */
class BackoffsCompletenessProperties extends AnyFlatSpec {

  /** Pattern families taken from the repo's own corpus (`StagedProgMatcherTests`,
    * `BackoffsCompletenessBoundaryTests`, `StagedProgNestedLoopTests`,
    * `StagedProgVariableWidthLoopTests`) so the suite covers what the engine is
    * actually exercised on, on both sides of the Theorem 1 boundary:
    *
    *   - ON the boundary (no ALT, no nested LOOP in the body) → Backoffs fast-path,
    *   - OFF it (alternation of any width, or a nested loop) → recursive path.
    *
    * `stagedProg`/`stagedCPS` are inline macros over string literals, so each
    * family is spelled out literally rather than built from a `re` variable.
    */
  private val families: Seq[BackoffsFamily] = Seq(
    // ── Backoffs fast-path: fixed-width, unambiguous bodies ──
    BackoffsFamily("(ab)*c", stagedProg("(ab)*c"), stagedCPS("(ab)*c"),
      stagedProgWithCaps("(ab)*c"), stagedCPSWithCaps("(ab)*c"), "abc", 6),
    BackoffsFamily("(abc)*d", stagedProg("(abc)*d"), stagedCPS("(abc)*d"),
      stagedProgWithCaps("(abc)*d"), stagedCPSWithCaps("(abc)*d"), "abcd", 5),
    BackoffsFamily("a*b", stagedProg("a*b"), stagedCPS("a*b"),
      stagedProgWithCaps("a*b"), stagedCPSWithCaps("a*b"), "ab", 8),
    BackoffsFamily("(?:ab)*c", stagedProg("(?:ab)*c"), stagedCPS("(?:ab)*c"),
      stagedProgWithCaps("(?:ab)*c"), stagedCPSWithCaps("(?:ab)*c"), "abc", 6),
    BackoffsFamily("(ab)+c", stagedProg("(ab)+c"), stagedCPS("(ab)+c"),
      stagedProgWithCaps("(ab)+c"), stagedCPSWithCaps("(ab)+c"), "abc", 6),
    // ── recursive path: alternation (equal-width, so unambiguous in fact, but the
    //    router is deliberately conservative: any ALT goes to recursion) ──
    BackoffsFamily("(a|b)*c", stagedProg("(a|b)*c"), stagedCPS("(a|b)*c"),
      stagedProgWithCaps("(a|b)*c"), stagedCPSWithCaps("(a|b)*c"), "abc", 6),
    BackoffsFamily("(a|a)*b", stagedProg("(a|a)*b"), stagedCPS("(a|a)*b"),
      stagedProgWithCaps("(a|a)*b"), stagedCPSWithCaps("(a|a)*b"), "ab", 8),
    // ── recursive path: alternation of unequal widths (Theorem 1 necessity) ──
    BackoffsFamily("(a|ab)*c", stagedProg("(a|ab)*c"), stagedCPS("(a|ab)*c"),
      stagedProgWithCaps("(a|ab)*c"), stagedCPSWithCaps("(a|ab)*c"), "abc", 6),
    BackoffsFamily("(a|aa)*c", stagedProg("(a|aa)*c"), stagedCPS("(a|aa)*c"),
      stagedProgWithCaps("(a|aa)*c"), stagedCPSWithCaps("(a|aa)*c"), "abc", 6),
    // ── recursive path: nested loops (Theorem 1 necessity) ──
    BackoffsFamily("(b*)*bc", stagedProg("(b*)*bc"), stagedCPS("(b*)*bc"),
      stagedProgWithCaps("(b*)*bc"), stagedCPSWithCaps("(b*)*bc"), "bc", 6),
    BackoffsFamily("(a*)*b", stagedProg("(a*)*b"), stagedCPS("(a*)*b"),
      stagedProgWithCaps("(a*)*b"), stagedCPSWithCaps("(a*)*b"), "ab", 8),
    BackoffsFamily("(a+)+b", stagedProg("(a+)+b"), stagedCPS("(a+)+b"),
      stagedProgWithCaps("(a+)+b"), stagedCPSWithCaps("(a+)+b"), "ab", 8),
    BackoffsFamily("((a|aa)*)b", stagedProg("((a|aa)*)b"), stagedCPS("((a|aa)*)b"),
      stagedProgWithCaps("((a|aa)*)b"), stagedCPSWithCaps("((a|aa)*)b"), "ab", 8),
    // ── recursive path: three-way alternation (the router tests ALT nodes, not
    //    branch counts, so a nested `a|b|c` must route the same way as `a|b`) ──
    BackoffsFamily("(a|b|c)*d", stagedProg("(a|b|c)*d"), stagedCPS("(a|b|c)*d"),
      stagedProgWithCaps("(a|b|c)*d"), stagedCPSWithCaps("(a|b|c)*d"), "abcd", 5),
    // ── recursive path: equal-width alternation of width 2. Unambiguous in fact,
    //    but the conservative router sends every ALT to recursion — this is the
    //    case that would break if the router were tightened without reproof ──
    BackoffsFamily("(ab|ba)*c", stagedProg("(ab|ba)*c"), stagedCPS("(ab|ba)*c"),
      stagedProgWithCaps("(ab|ba)*c"), stagedCPSWithCaps("(ab|ba)*c"), "abc", 6),
    // ── recursive path: a loop nested inside a loop inside a loop ──
    BackoffsFamily("((ab)+)*c", stagedProg("((ab)+)*c"), stagedCPS("((ab)+)*c"),
      stagedProgWithCaps("((ab)+)*c"), stagedCPSWithCaps("((ab)+)*c"), "abc", 4),
    // ── mixed: sequential loops sharing a suffix ──
    BackoffsFamily("((a*)b*)bc", stagedProg("((a*)b*)bc"), stagedCPS("((a*)b*)bc"),
      stagedProgWithCaps("((a*)b*)bc"), stagedCPSWithCaps("((a*)b*)bc"), "abc", 5)
  )

  it should "agree with the CPS substrate on every short string (boolean), on both sides of the boundary" in {
    for (f <- families) {
      var accepts = 0
      var rejects = 0
      for (s <- f.strings) {
        val p = f.prog(s)
        val c = f.cps(s)
        withClue(s"[${f.label}] prog=$p cps=$c on '$s'\n") { p shouldBe c }
        if (p) accepts += 1 else rejects += 1
      }
      // Non-vacuity: a family that accepts every string (or none) proves nothing.
      withClue(
        s"[${f.label}] enumeration over '${f.alphabet}' up to length ${f.maxLen} " +
          s"must contain both verdicts (accepted=$accepts rejected=$rejects)\n"
      ) {
        accepts should be > 0
        rejects should be > 0
      }
    }
    succeed
  }

  it should "agree with the CPS substrate on capture slots too" in {
    // Capture agreement is the sharper test of the two: the Backoffs path threads
    // the loop's exit continuation, the recursive path implements last-iteration-wins
    // plus rollback, and `docs/capture-semantics.md` claims the two engines agree.
    for (f <- families) {
      for (s <- f.strings) {
        val p = f.progCaps(s).map(_.toList)
        val c = f.cpsCaps(s).map(_.toList)
        withClue(s"[${f.label}] progCaps=$p cpsCaps=$c on '$s'\n") { p shouldBe c }
      }
    }
    succeed
  }

  it should "reproduce the two Theorem 1 witnesses (and pin them to `true`)" in {
    // Witness 1: greedy `forward` takes "a" ⟹ chain {0,1}; the match needs the
    // continuation `c` at position 2, which lies on the chain {0,2} the greedy pass
    // never recorded.
    withClue("(a|ab)*c on \"abc\": needs the continuation at position 2\n") {
      stagedProg("(a|ab)*c")("abc") shouldBe true
    }
    // Witness 2: greedy eats "bb" (width 2) ⟹ chain {2,0}; the match needs position
    // 1 (the inner loop giving one `b` back).
    withClue("(b*)*bc on \"bbc\": needs position 1, off the width-2 greedy chain\n") {
      stagedProg("(b*)*bc")("bbc") shouldBe true
    }
  }
}
