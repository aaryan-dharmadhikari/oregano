/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

/** Java parity for the *iterative* epsilon closure.
  *
  * `IterativeAddTests` pins a handful of expected spans for programs over the 512-instruction
  * threshold. This suite checks the same path against `java.util.regex` over a corpus of large
  * counted repetitions and all short inputs, including the capture slot that wraps the whole
  * repetition (captures *inside* it are excluded, as java's spans there are not an oracle).
  */
class IterativeAddParity extends AnyFlatSpec with Matchers {

  private val patterns = List(
    "a{0,200}?b",
    "a{0,200}b",
    "(a{0,200})?b",
    "(a{200,400}b)",
    "((?:a|b){200}c)",
    "((?:ab|a){200}c)",
    "((?:a|ab){200}c)",
    "((?:a?b){200}c)"
  )

  private def inputs: List[String] = {
    val alphabet = List("a", "b")
    def ofLen(n: Int): List[String] =
      if (n == 0) List("")
      else for (c <- alphabet; rest <- ofLen(n - 1)) yield c + rest
    (0 to 4).toList.flatMap(ofLen) ++ List(
      "a" * 200 + "b", "a" * 300 + "b", "a" * 500 + "b", "a" * 200 + "c",
      "ab" * 100 + "c", "a" * 199 + "b", "a" * 201 + "b"
    )
  }

  private def javaFind(re: String, in: String): Option[Array[Int]] = {
    val m = java.util.regex.Pattern.compile(re).matcher(in)
    if (!m.find()) None
    else Some((0 to m.groupCount).flatMap(i => List(m.start(i), m.end(i))).toArray)
  }

  it should "agree with java on verdict, group 0 and the outer capture" in {
    var compares = 0
    patterns.foreach { re =>
      val c = Pattern.compile(re)
      val prog = ProgramCompiler.compileRegexp(c.pattern, c.groupCount)
      prog.numInst should be > 512
      inputs.foreach { in =>
        withClue(s"/$re/ on '$in': ") {
          val expected = javaFind(re, in)
          val got = CPSMatcher.re2FindCaps(prog, in, 0)
          if (expected.isEmpty) {
            assert(got.isDefined, "must still be lowerable")
            assert(got.flatten.isEmpty, "found a match java does not")
          }
          else {
            assert(got.isDefined, "must still be lowerable")
            val g = got.flatten.getOrElse(fail("no match where java finds one"))
            val w = expected.get
            assert(g(0) == w(0) && g(1) == w(1),
              s"group 0 ${(g(0), g(1))} vs java ${(w(0), w(1))}")
            if (c.groupCount > 0 && 2 < g.length) {
              assert(g(2) == w(2) && g(3) == w(3),
                s"group 1 ${(g(2), g(3))} vs java ${(w(2), w(3))}"): Unit
            }
          }
          compares += 1
        }
      }
    }
    info(s"$compares large-pattern cases agreed with java")
    assert(compares > 250, s"only $compares cases ran")
  }
}
