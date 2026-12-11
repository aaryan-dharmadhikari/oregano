/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.prop.TableDrivenPropertyChecks.*

/** Differential test for the *public* capture-span API, `Regex.matchesWithCaps`.
  *
  * `java.util.regex.Matcher` is the oracle. Its `start(i)/end(i)` are exactly the slots
  * Oregano returns (`[start_0, end_0, start_1, end_1, …]`, group 0 = the whole match, `-1`
  * for a group that did not participate; see docs/capture-semantics.md), and `matches()` is
  * the same whole-match anchoring, so the two are compared with no hand-computed expectations.
  *
  * Every pattern is checked group by group (start *and* end) over every input in a small
  * exhaustive language, which is what actually pins greedy precedence under repetition,
  * last-iteration-wins, unmatched alternation branches and the final-empty-iteration rule.
  *
  * The one exception is Java's capture-leak-on-backtrack wart (a quantifier that abandons an
  * iteration leaves the *nested* group pointing at the abandoned iteration; see
  * docs/capture-semantics.md). Oregano deliberately rolls the nested captures back instead,
  * like RE2/Rust/Go. Those exact cases live in `documentedDivergences` and both sides are
  * asserted explicitly, so the boundary is visible here and cannot drift in either direction.
  */
class CaptureParityTests extends AnyFlatSpec {

  private def allStrings(alphabet: String, maxLen: Int): Seq[String] = {
    val chars = alphabet.map(_.toString)
    def go(len: Int): Seq[String] =
      if (len == 0) Seq("")
      else for { p <- go(len - 1); c <- chars } yield p + c
    (0 to maxLen).flatMap(go)
  }

  /** Java's whole-match capture slots, in Oregano's layout, or None if there is no full match. */
  private def javaCaps(re: java.util.regex.Pattern, in: String): Option[List[Int]] = {
    val m = re.matcher(in)
    if (m.matches()) Some((0 to m.groupCount).flatMap(i => List(m.start(i), m.end(i))).toList)
    else None
  }

  /** A pinned case where Java leaks a capture from an abandoned backtrack path and Oregano,
    * by design, does not. `javaSlots`/`oreganoSlots` are the full slot arrays of both sides.
    */
  private final case class Divergence(javaSlots: List[Int], oreganoSlots: List[Int], reason: String)

  /** Every case below is the same wart: a `*`/`+` body captures, its last iteration is abandoned
    * when the rest of the pattern backtracks, and java leaves the *nested* group pointing into the
    * abandoned iteration while restoring the loop's own group. Oregano rolls the nested group back
    * with it, so its spans are always consistent with the winning match (as RE2/Rust/Go do). This
    * is docs/capture-semantics.md's documented boundary — the values are pinned on both sides so
    * neither "fixing" Oregano toward java nor java drifting goes unnoticed.
    */
  private val documentedDivergences: Map[(String, String), Divergence] = Map(
    ("((a))+(a)", "aa") -> Divergence(
      List(0, 2, 0, 1, 1, 2, 1, 2), List(0, 2, 0, 1, 0, 1, 1, 2),
      "java keeps g2 = [1,2] from the abandoned `+` iteration (g3's span); oregano rolls it back to the winning iteration's [0,1]"
    ),
    ("((a))+(a)", "aaa") -> Divergence(
      List(0, 3, 1, 2, 2, 3, 2, 3), List(0, 3, 1, 2, 1, 2, 2, 3),
      "java keeps g2 = [2,3] from the abandoned third iteration (g3's span); oregano rolls it back to [1,2], matching g1"
    ),
    ("(([c])[b])+(cb)", "cbcb") -> Divergence(
      List(0, 4, 0, 2, 2, 3, 2, 4), List(0, 4, 0, 2, 0, 1, 2, 4),
      "java keeps g2 = [2,3] from the abandoned second iteration; oregano rolls it back to [0,1], matching g1"
    ),
    ("(([ac]))*c", "c") -> Divergence(
      List(0, 1, -1, -1, 0, 1), List(0, 1, -1, -1, -1, -1),
      "the loop wins zero iterations so g1 is unmatched; java still leaks g2 = [0,1] from the abandoned one, oregano leaves it unmatched"
    ),
    ("(([ac]))*c", "ac") -> Divergence(
      List(0, 2, 0, 1, 1, 2), List(0, 2, 0, 1, 0, 1),
      "java keeps g2 = [1,2] from the abandoned second iteration (the trailing `c`); oregano rolls it back to [0,1]"
    ),
    ("(([ac]))*c", "cc") -> Divergence(
      List(0, 2, 0, 1, 1, 2), List(0, 2, 0, 1, 0, 1),
      "java keeps g2 = [1,2] from the abandoned second iteration (the trailing `c`); oregano rolls it back to [0,1]"
    ),
    ("(([ac]))*c", "aac") -> Divergence(
      List(0, 3, 1, 2, 2, 3), List(0, 3, 1, 2, 1, 2),
      "java keeps g2 = [2,3] from the abandoned final iteration (the trailing `c`); oregano rolls it back to [1,2]"
    ),
    ("(([ac]))*c", "acc") -> Divergence(
      List(0, 3, 1, 2, 2, 3), List(0, 3, 1, 2, 1, 2),
      "java keeps g2 = [2,3] from the abandoned final iteration (the trailing `c`); oregano rolls it back to [1,2]"
    ),
    ("(([ac]))*c", "cac") -> Divergence(
      List(0, 3, 1, 2, 2, 3), List(0, 3, 1, 2, 1, 2),
      "java keeps g2 = [2,3] from the abandoned final iteration (the trailing `c`); oregano rolls it back to [1,2]"
    ),
    ("(([ac]))*c", "ccc") -> Divergence(
      List(0, 3, 1, 2, 2, 3), List(0, 3, 1, 2, 1, 2),
      "java keeps g2 = [2,3] from the abandoned final iteration (the trailing `c`); oregano rolls it back to [1,2]"
    )
  )

  private val visitedDivergences = scala.collection.mutable.Set.empty[(String, String)]

  private def check(pattern: String, alphabet: String, maxLen: Int): Unit = {
    val re = oregano.Regex.runtime(pattern)
    val javaRe = java.util.regex.Pattern.compile(pattern)
    val groupCount = javaRe.matcher("").groupCount
    var compared = 0
    var diverged = 0
    val mismatches = scala.collection.mutable.ListBuffer.empty[String]
    for (input <- allStrings(alphabet, maxLen)) {
      val expected = javaCaps(javaRe, input)
      val actual = re.matchesWithCaps(input).map(_.toList)

      // negative-width guard: no slot may ever point outside the input or end before it starts
      for (caps <- actual) {
        def guard(g: Int) = {
          val s = caps(2 * g)
          val e = caps(2 * g + 1)
          withClue(s"$pattern on '$input' group $g: span [$s, $e] violates -1 <= s <= e <= ${input.length}: ") {
            (s >= -1 && s <= e && e <= input.length) shouldBe true
            (s == -1) shouldBe (e == -1)
          }
        }
        caps.length shouldBe 2 * (groupCount + 1)
        (0 to groupCount).foreach(guard)
      }

      documentedDivergences.get((pattern, input)) match {
        case Some(div) =>
          diverged += 1
          visitedDivergences += ((pattern, input))
          withClue(s"$pattern on '$input' (documented divergence: ${div.reason}): ") {
            expected shouldBe Some(div.javaSlots)
            actual shouldBe Some(div.oreganoSlots)
          }
        case None =>
          (actual, expected) match {
            case (None, None) => ()
            case (Some(a), Some(e)) =>
              for (g <- 0 to groupCount) {
                withClue(s"$pattern on '$input' group $g: ") {
                  compared += 1
                  (a(2 * g), a(2 * g + 1)) shouldBe (e(2 * g), e(2 * g + 1))
                }
              }
            case _ =>
              mismatches += s"'$input': oregano=$actual java=$expected"
          }
      }
    }

    withClue(s"$pattern: ${mismatches.size} input(s) disagreed with java.util.regex:\n  ${mismatches.take(12).mkString("\n  ")}\n") {
      mismatches shouldBe empty
    }
    info(s"$pattern: $compared group spans agreed with java.util.regex, $diverged documented divergence(s)")
  }

  private val parityTable = Table(
    ("pattern", "alphabet", "maxLen"),
    // 1-4 groups
    ("(a)(b)", "ab", 4),
    ("((a)(b))", "ab", 4),
    ("(a)*b", "ab", 6),
    ("(a)+b", "ab", 5),
    ("(a)|(b)", "ab", 3),
    ("(a*)(b*)", "ab", 5),
    ("(abc|def)(g)", "abcdefg", 4),
    ("((a)|(b))+", "ab", 6),
    ("(a)(?:b)(c)", "abc", 5),
    // no groups at all: still 2 slots (group 0 only)
    ("abc", "abc", 3),
    // documented quantifier-leak-on-backtrack cases from docs/capture-semantics.md
    ("((a))+(a)", "a", 3),
    ("(([c])[b])+(cb)", "bc", 4),
    ("(([ac]))*c", "ac", 3)
  )

  behavior of "Regex.runtime(s).matchesWithCaps"

  it should "report the same spans as java.util.regex for every group, over every short input" in {
    forAll(parityTable) { (pattern, alphabet, maxLen) => check(pattern, alphabet, maxLen) }
  }

  it should "exercise every pinned divergence (no stale allowlist entries)" in {
    visitedDivergences.toSet shouldBe documentedDivergences.keySet
  }

  it should "use slots that internal.Match reads back as java's group texts" in {
    // guards the layout contract: group 0 whole match, 2 slots per group, -1 for no participation
    val cases = Table(
      ("pattern", "input"),
      ("(a)(b)", "ab"),
      ("((a)(b))", "ab"),
      ("(a)|(b)", "b"),
      ("(a*)(b*)", "aab"),
      ("((a)|(b))+", "ba"),
      ("(a)(?:b)(c)", "abc"),
      ("abc", "abc")
    )

    forAll(cases) { (pattern, input) =>
      val caps = oregano.Regex.runtime(pattern).matchesWithCaps(input).get
      val jm = java.util.regex.Pattern.compile(pattern).matcher(input)
      jm.matches() shouldBe true

      val md = new Match(input, caps, jm.groupCount)
      withClue(s"$pattern on '$input': ") {
        md.matched shouldBe jm.group(0)
        md.subgroups shouldBe (1 to jm.groupCount).map(jm.group).toList
      }
    }
  }

  it should "return None for a non-matching input even when a prefix matches" in {
    val re = oregano.Regex.runtime("(a)(b)")
    re.matchesWithCaps("abab") shouldBe None
    re.matchesWithCaps("ac") shouldBe None
    re.matchesWithCaps("") shouldBe None
    re.matchesWithCaps("ab").map(_.toList) shouldBe Some(List(0, 2, 0, 1, 1, 2))
  }

  it should "agree with java for `X?` if the subset grows to support it, and say so if it doesn't" in {
    // `(a)?b` and `(a(b)?)+` are in this unit's brief, but `?` is not part of the subset
    // docs/capture-semantics.md covers: the parser's postfix operators are `*` and `+` only.
    // Rather than drop them silently (or pin a rejection that would go stale the day `?` lands),
    // record which of the two worlds we are in: unsupported -> noted here; supported -> it must
    // already agree with java on the same group-by-group terms as the table above.
    for ((pattern, input) <- List(("(a)?b", "ab"), ("(a)?b", "b"), ("(a(b)?)+", "aab"))) {
      val javaRe = java.util.regex.Pattern.compile(pattern)
      val supported =
        try Right(oregano.Regex.runtime(pattern).matchesWithCaps(input).map(_.toList))
        catch case _: IllegalArgumentException => Left(())

      supported match {
        case Right(actual) =>
          withClue(s"$pattern on '$input' is now supported, so it must match java: ") {
            actual shouldBe javaCaps(javaRe, input)
          }
        case Left(_) =>
          info(s"$pattern: `?` still outside the supported subset (not compared)")
      }
    }
  }
}
