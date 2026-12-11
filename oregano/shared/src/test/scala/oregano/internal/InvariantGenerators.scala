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
  * The alphabet is `{a, b, c}` and the pattern subset is what the front end
  * accepts after the u1-u5 merges: literals, classes (`[abc]`, `[^…]`, `[a-c]`,
  * the predefined `\d \D \w \W \s \S \h \H \v \V`, `\p{…}`/`\P{…}`), `\Q…\E`,
  * `.`, `|`, concatenation, the quantifiers `* + ? {n} {n,} {n,m}`, capturing
  * `(…)`, non-capturing `(?:…)`, and the zero-width assertions `^ $ \b \B \A
  * \z \Z`.
  *
  * Lazy quantifiers (`a*?`, `a+?`, `a??`, `{n,m}?`) are *not* generated: the
  * parser rejects them, because without laziness they would have to mean the
  * greedy `(a*)?`, which accepts more strings than java's lazy form. Repetition
  * bounds are capped at 3 so that the backtracking engines stay inside their
  * budget on 16-character inputs.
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
    * match everything. `\p{…}` is included in both polarities for the same
    * reason; `\R` and the vertical/ horizontal whitespace sets match nothing
    * here, which is the mismatch path. */
  private val anyCharG: Gen[String] = Gen.oneOf(
    ".", "\\D", "\\W", "\\S", "\\d", "\\w", "\\s",
    "\\h", "\\H", "\\v", "\\V", "\\R",
    "\\p{Lower}", "\\p{Alpha}", "\\p{Digit}", "\\P{Alpha}", "\\P{Lower}"
  )

  /** `\Q…\E` quotes its contents, so it is a literal with no metacharacters in it. */
  private val quoteG: Gen[String] = Gen.oneOf("\\Qa\\E", "\\Qab\\E", "\\Qa|b\\E", "\\Q.a\\E")

  /** Zero-width assertions. They take no quantifier here: `^*` is legal in java but
    * says nothing these suites need, and keeping them bare keeps the generated
    * patterns readable. */
  private val anchorG: Gen[String] = Gen.oneOf("^", "$", "\\b", "\\B", "\\A", "\\z", "\\Z")

  private def atomG(d: Int): Gen[String] =
    if (d <= 0) Gen.oneOf(litG, classG, anyCharG, classSyntaxG, quoteG)
    else Gen.frequency(
      3 -> litG,
      2 -> classG,
      2 -> regexG(d - 1).map(r => s"($r)"),
      1 -> regexG(d - 1).map(r => s"(?:$r)"),
      1 -> anyCharG,
      1 -> classSyntaxG,
      1 -> quoteG
    )

  /** `{n}`, `{n,}`, `{n,m}` with small bounds: enough to exercise the counted forms
    * without handing the backtracking engines a 9-fold repetition of `(a|aa)`. */
  private val countedG: Gen[String] =
    for
      n <- Gen.choose(0, 2)
      q <- Gen.oneOf(s"{$n}", s"{$n,}", s"{$n,${n + 2}}")
    yield q

  private def quantG(d: Int): Gen[String] =
    Gen.frequency(
      60 -> (for { a <- atomG(d); q <- Gen.oneOf("", "", "", "*", "+", "?") } yield a + q),
      12 -> (for { a <- atomG(d); q <- countedG } yield a + q),
      8 -> (for { a <- atomG(d); b <- atomG(d) } yield s"$a$b"),
      4 -> anchorG
    )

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
