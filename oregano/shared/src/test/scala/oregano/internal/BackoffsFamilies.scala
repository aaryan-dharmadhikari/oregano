/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import oregano.internal.StagedMatchers.{stagedCPS, stagedCPSWithCaps, stagedProg, stagedProgWithCaps}

/** The Theorem 1 corpus, shared so that more than one invariant can sweep it:
  * `BackoffsCompletenessProperties` compares the staged Prog matcher to the staged
  * CPS substrate over it, and `EngineAgreementProperties` (JVM, java oracle) uses the
  * same corpus to break the tie — two Oregano engines agreeing can hide a bug they
  * share, java cannot agree with a shared bug.
  *
  * `stagedProg`/`stagedCPS` are inline macros over string literals, so every family is
  * spelled out literally below rather than built from a `label` value.
  */
private[internal] final case class BackoffsFamily(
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

object BackoffsFamilies {
  val all: Seq[BackoffsFamily] = Seq(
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
}
