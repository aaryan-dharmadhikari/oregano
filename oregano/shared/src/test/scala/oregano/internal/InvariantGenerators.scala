/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalacheck.Gen

/** Generators and enumerators shared by the executable constraint-verification
  * suites (see `docs/verification.md`).
  *
  * Deliberately free of `java.util.regex` so one generator drives both the
  * JVM-only engine-agreement suite (which bolts java on as an oracle) and the
  * portable suites (capture sanity, determinism) that also run on Scala.js and
  * Scala Native.
  *
  * The alphabet is `{a, b, c}` and the pattern subset is the one `PatternBuilder`
  * accepts: literals, `[abc]` classes (plus negation `[^…]`, ranges `[a-c]` and the
  * predefined `\d \D \w \W \s \S`), `.`, `|`, concatenation, `*`, `+`, capturing
  * `(…)` and non-capturing `(?:…)`. `?`, `{n,m}`, lazy quantifiers, anchors,
  * lookaround, backreferences and `\p{…}` are outside it — most are rejected
  * outright by the parser or `PatternBuilder` (see the Exclusions section of
  * `docs/verification.md`).
  */
object InvariantGenerators {

  val charG: Gen[Char] = Gen.oneOf('a', 'b', 'c')

  private val litG: Gen[String] = charG.map(_.toString)

  private val classG: Gen[String] =
    Gen.nonEmptyListOf(charG).map(cs => cs.distinct.sorted.mkString("[", "", "]"))

  /** Class syntax beyond plain sets: negation and ranges. Over the `{a, b, c}`
    * alphabet these are semantically redundant with `classG` (there is nothing
    * outside the alphabet to negate into), but they exercise the *parser* and the
    * `PatternBuilder` lowering, which is where a class bug would live. */
  private val classSyntaxG: Gen[String] = Gen.oneOf(
    "[^abc]", "[^a]", "[^bc]", "[a-c]", "[a-b]", "[b-c]", "[a-cb]"
  )

  /** Atoms with semantics that do not depend on the alphabet: `.` matches any
    * single non-newline character and the inputs never contain a newline, so on
    * this domain `.` is exactly "one character". The predefined classes are
    * included deliberately even though `\d`, `\w` and `\s` match nothing over
    * `{a, b, c}` — the empty-class path is worth covering, and their negations
    * match everything. */
  private val anyCharG: Gen[String] = Gen.oneOf(".", "\\D", "\\W", "\\S", "\\d", "\\w", "\\s")

  private def atomG(d: Int): Gen[String] =
    if (d <= 0) Gen.oneOf(litG, classG, anyCharG, classSyntaxG)
    else Gen.frequency(
      3 -> litG,
      2 -> classG,
      2 -> regexG(d - 1).map(r => s"($r)"),
      1 -> regexG(d - 1).map(r => s"(?:$r)"),
      1 -> anyCharG,
      1 -> classSyntaxG
    )

  private def quantG(d: Int): Gen[String] =
    for { a <- atomG(d); q <- Gen.oneOf("", "", "", "*", "+") } yield a + q

  private def concatG(d: Int): Gen[String] =
    for { n <- Gen.choose(1, 3); ps <- Gen.listOfN(n, quantG(d)) } yield ps.mkString

  private def regexG(d: Int): Gen[String] =
    if (d <= 0) quantG(0)
    else Gen.frequency(3 -> concatG(d), 1 -> (for { l <- concatG(d); r <- concatG(d) } yield s"$l|$r"))

  /** A pattern in the supported subset, at most 30 characters. */
  val genRegex: Gen[String] = regexG(2).suchThat(s => s.nonEmpty && s.length <= 30)

  /** An input over the same alphabet, at most 6 characters. */
  val genInput: Gen[String] =
    for { n <- Gen.choose(0, 6); cs <- Gen.listOfN(n, charG) } yield cs.mkString

  /** Every string over `alphabet` of length `0 to maxLen`, in shortlex order.
    * Used by the exhaustive (non-sampled) completeness suites. */
  def allStrings(alphabet: String, maxLen: Int): Vector[String] = {
    val cs = alphabet.map(_.toString)
    def go(n: Int): Vector[String] = if (n == 0) Vector("") else for { p <- go(n - 1); c <- cs } yield p + c
    (0 to maxLen).foldLeft(Vector.empty[String])((acc, n) => acc ++ go(n))
  }

  /** Compile with Oregano's own front end: parser + `PatternBuilder`.
    * Returns `None` for anything the front end rejects, so generator drift can
    * never turn into a spurious failure about the *engines*. */
  def compile(pattern: String): Option[PatternResult] =
    try Some(Pattern.compile(pattern)) catch { case _: IllegalArgumentException => None }

  /** Oregano front end plus the Prog IR the two runtime engines consume. */
  def compileProg(pattern: String): Option[(PatternResult, Prog)] =
    compile(pattern).map(pr => (pr, ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)))
}
