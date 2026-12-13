/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec

/** Capture spans survive the budget hand-off.
  *
  * `CPSMatcher.matchesWithCaps` is budgeted and, when the budget is exhausted, finishes on
  * `RE2Machine`, which threads a capture array per thread in the Pike VM. This suite pins
  * that the spans that come back are the ones `java.util.regex` reports -- not just a
  * verdict -- by forcing the hand-off with a budget small enough that the backtracking
  * search cannot complete, on patterns whose captures are unambiguous.
  */
class CaptureFallbackTests extends AnyFlatSpec {

  private def javaCaps(re: String, in: String): Option[List[Int]] = {
    val m = java.util.regex.Pattern.compile(re).matcher(in)
    if (m.matches()) Some((0 to m.groupCount).flatMap(i => List(m.start(i), m.end(i))).toList) else None
  }

  private val cases: List[(String, List[String])] = List(
    ("(a*)b", List("b", "ab", "aaab", "baab")),
    ("(ab)*c", List("c", "abc", "ababc", "abx")),
    ("(a)(b*)", List("ab", "abb", "a", "abc")),
    ("((a|b)c)*d", List("d", "acd", "acbcd", "acx")),
    ("(a+)(b+)", List("ab", "aabbb", "a", "abab")),
    ("x(a|ab)y", List("xay", "xaby", "xy", "xab"))
  )

  it should "report java's spans when the budget forces the linear hand-off" in {
    cases.foreach { case (re, inputs) =>
      val pr  = Pattern.compile(re)
      val pat = pr.pattern
      inputs.foreach { in =>
        val expected = javaCaps(re, in)
        // budget 1 guarantees the CPS search aborts on its first step
        val got = CPSMatcher.matchesWithCapsBudget(pat, pr.groupCount, in, 1L).map(_.toList)
        withClue(s"regex='$re' input='$in': ") {
          assert(got == expected, s"hand-off spans $got differ from java $expected")
        }
      }
    }
  }

  it should "keep the unbudgeted result identical to the handed-off one" in {
    cases.foreach { case (re, inputs) =>
      val pr = Pattern.compile(re)
      inputs.foreach { in =>
        val normal = CPSMatcher.matchesWithCaps(pr.pattern, pr.groupCount, in).map(_.toList)
        val forced = CPSMatcher.matchesWithCapsBudget(pr.pattern, pr.groupCount, in, 1L).map(_.toList)
        withClue(s"regex='$re' input='$in': ") {
          assert(normal == forced, s"budget changed the answer: $normal vs $forced")
        }
      }
    }
  }
}
