/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import oregano.Regex

/** `RE2Machine.add` has two implementations. Programs of 512 instructions or fewer use the
  * recursive one, which is a little faster; larger programs use an iterative one because a
  * counted repetition is expanded by `PatternBuilder`, and `a{0,2000}b` is a 6000-instruction
  * ALT/NOP chain that overflows the JVM stack in the recursive form.
  *
  * The iterative form must produce the same queue, in the same order, with the same captures;
  * these are the programs that exercise it. They are all over the 512 threshold by construction,
  * which the first assertion in each case checks.
  */
class IterativeAddTests extends AnyFlatSpec with Matchers {

  private def findCaps(re: String, in: String): Array[Int] = {
    val c = Pattern.compile(re)
    val prog = ProgramCompiler.compileRegexp(c.pattern, c.groupCount)
    withClue(s"/$re/ has ${prog.numInst} instructions; it must use the iterative closure: ") {
      prog.numInst should be > 512
    }
    val res = CPSMatcher.re2FindCaps(prog, in, 0)
    withClue(s"/$re/ must be lowerable: ") {
      res.isDefined shouldBe true
    }
    res.flatten.getOrElse(fail(s"/$re/ on '$in' found no match"))
  }

  private def span(caps: Array[Int], g: Int): (Int, Int) = (caps(2 * g), caps(2 * g + 1))

  it should "lower and match a large lazy counted repetition" in {
    val caps = findCaps("a{0,600}?b", "a" * 600 + "b")
    span(caps, 0) shouldBe ((0, 601))
  }

  it should "find the leftmost position a large lazy counted repetition can start at" in {
    // 700 a's then b: a match may consume at most 600 a's, so the leftmost start is 100.
    val caps = findCaps("a{0,600}?b", "a" * 700 + "b")
    span(caps, 0) shouldBe ((100, 701))
  }

  it should "capture the iteration of a large counted repetition exactly once" in {
    val caps = findCaps("(a{0,600})?b", "a" * 600 + "b")
    span(caps, 0) shouldBe ((0, 601))
    span(caps, 1) shouldBe ((0, 600))

    val shifted = findCaps("(a{0,600})?b", "a" * 700 + "b")
    span(shifted, 0) shouldBe ((100, 701))
    span(shifted, 1) shouldBe ((100, 700))
  }

  it should "handle a large greedy optional chain and a large alternation" in {
    val greedy = findCaps("a{0,600}b", "a" * 600 + "b")
    span(greedy, 0) shouldBe ((0, 601))

    val alt = findCaps("((a|b){600})c", "a" * 600 + "c")
    span(alt, 0) shouldBe ((0, 601))
    span(alt, 1) shouldBe ((0, 600))
  }

  it should "be reachable through the public runtime engine" in {
    val re = "(a{0,600})?b"
    val rt = Regex.runtimeEngine(re)
    rt.findFirstIn("a" * 600 + "b") shouldBe Some("a" * 600 + "b")
    rt.findFirstIn("a" * 700 + "b") shouldBe Some("a" * 600 + "b")
  }
}
