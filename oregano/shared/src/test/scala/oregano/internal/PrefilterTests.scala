/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers.*

/** The prefilter is an optimisation that can only ever make the engines *reject faster*,
  * so its failure mode is silent and catastrophic: a wrong necessary condition turns
  * true matches into false. These are the cases where a plausible-looking analysis gets
  * it wrong.
  */
class PrefilterTests extends AnyFlatSpec {

  private def pf(re: String): Prefilter = Prefilter.of(Pattern.compile(re).pattern)

  it should "take a literal prefix and suffix through a fixed literal concatenation" in {
    val p = pf("abc")
    p.minLength shouldBe 3
    p.prefix shouldBe "abc"
    p.suffix shouldBe "abc"
  }

  it should "not claim a prefix for a leading element that can match empty" in {
    // `(abc)*d` can start with "a" *or* with "d": the literal `d` is not at position 0.
    // The first version of this analysis got exactly this wrong and rejected every
    // "a..." input in the suite.
    val p = pf("(abc)*d")
    p.prefix shouldBe ""
    p.suffix shouldBe "d"
    p.minLength shouldBe 1
  }

  it should "keep a prefix across a zero-width assertion" in {
    // `^abc` starts with "abc": the assertion moves no input position
    pf("^abc").prefix shouldBe "abc"
  }

  it should "require only the characters that both alternation branches require" in {
    // `a(b|c)d`: `b` and `c` are alternatives, so neither is required; `a` and `d` are
    pf("a(b|c)d").required shouldBe Set('a'.toInt, 'd'.toInt)
    // `(ab|ac)`: only `a` is common
    pf("(ab|ac)").required shouldBe Set('a'.toInt)
  }

  it should "require nothing from inside an optional or a star" in {
    pf("(a)?b").required shouldBe Set('b'.toInt)
    pf("(a)*b").required shouldBe Set('b'.toInt)
    pf("(a)+b").required shouldBe Set('a'.toInt, 'b'.toInt)
  }

  it should "count the minimum length honestly" in {
    pf("a{3}").minLength shouldBe 3
    pf("(ab){2}").minLength shouldBe 4
    pf("(ab)*").minLength shouldBe 0
    pf("ab?").minLength shouldBe 1
  }

  it should "never reject a real match (the property that matters)" in {
    // Spot-check the directions the analysis can get wrong, without java: for every
    // pattern/input pair from the generator where the engine matches, the prefilter
    // must have said "maybe".
    val cases = List(
      ("abc", "abc"), ("(abc)*d", "abcd"), ("(abc)*d", "d"), ("^abc", "abc"),
      ("a(b|c)d", "abd"), ("a(b|c)d", "acd"), ("(ab|ac)", "ac"), ("(a)?b", "b"),
      ("(a)+b", "aab"), ("a{3}", "aaa"), ("(ab){2}", "abab"), ("[a-z]*#", "#"),
      ("(?:a+)+b", "aab"), ("(a|ab)*c", "abc")
    )
    cases.foreach { case (re, in) =>
      val pr  = Pattern.compile(re)
      val p   = Prefilter.of(pr.pattern)
      val hit = CPSMatcher.matches(pr.pattern, pr.groupCount, in)
      withClue(s"$re on '$in' matched=$hit but prefilter said no\n") {
        if (hit) { p.mayFullMatch(in) shouldBe true; () }
      }
    }
  }

  it should "find the required character inside a counted repetition" in {
    // the pathology bench flagged (a{1,10}){1,10}b on "a"*n: the input has no 'b', so a
    // working filter rejects in microseconds and the engine never runs
    val p = pf("(a{1,10}){1,10}b")
    assert(p.required.contains('b'.toInt), s"required was ${p.required}")
    assert(!p.mayContainMatch("a" * 32), "should reject an input with no 'b'")
    assert(p.mayContainMatch("a" * 32 + "b"))
  }

  it should "make no first-character claim for a class too large to list" in {
    // `.` is the whole BMP. Building a set of it cost 65 536 insertions per analysis pass and made
    // `(.*)*b` take 20-28 ms to compile; the analysis now counts ranges and gives up. What must not
    // change is the answer: a big class makes no claim, a small one does.
    def firstOf(re: String): Set[Int] = Prefilter.of(Pattern.compile(re).pattern).first
    firstOf(".") shouldBe Set.empty
    firstOf(".*b") shouldBe Set.empty
    firstOf("[^a]*b") shouldBe Set.empty
    firstOf("ab") shouldBe Set('a'.toInt)
    // the loop is nullable, so a match either starts with a-z or is just "#": both are claimed
    firstOf("[a-z]*#") shouldBe (('a' to 'z').map(_.toInt).toSet + '#'.toInt)
  }
}
