/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import oregano.{Regex, regex}

/** Counted repetition, exhaustively over every short input.
  *
  * `{n,m}` is the construct that has produced the most trouble on this branch: it could not be
  * staged at all (unsupported `NOP`), it exhausted the compiler heap once `NOP` was handled, it
  * is one of the two patterns Oregano wrongly accepts (`[a-\d]` aside), and the Backoffs fast
  * path exists precisely because fixed-width repetition is where a backtracker goes
  * exponential. The degenerate bounds are the ones no example reaches: `a{0}`, `a{0,0}`,
  * `a{0,1}`, `a{2,}`.
  *
  * Every pattern is matched against every string over `{a,b}` of length 0..4 on both the staged
  * path and the runtime engine, with capture spans compared to java.
  *
  * `a{1,0}` (min > max) is absent because java rejects it and so does the macro -- a compile
  * error cannot be part of a test that calls the staged path. `ParserDifferential` covers
  * rejection.
  */
class CountingProperties extends AnyFlatSpec {

  private val patterns = List(
    "a{0}",
    "a{0,0}",
    "a{0,1}",
    "a{2}",
    "a{2,}",
    "a{2,3}",
    "a{0,2}b",
    "(ab){0,2}",
    "(ab){1,2}",
    "(a|ab){1,2}",
    "(a*){2}",
    "(a?){2}",
    "a{2,3}b{1,2}"
  )

  private def staged(re: String): Regex[?] = re match {
    case "a{0}"          => "a{0}".regex
    case "a{0,0}"        => "a{0,0}".regex
    case "a{0,1}"        => "a{0,1}".regex
    case "a{2}"          => "a{2}".regex
    case "a{2,}"         => "a{2,}".regex
    case "a{2,3}"        => "a{2,3}".regex
    case "a{0,2}b"       => "a{0,2}b".regex
    case "(ab){0,2}"     => "(ab){0,2}".regex
    case "(ab){1,2}"     => "(ab){1,2}".regex
    case "(a|ab){1,2}"   => "(a|ab){1,2}".regex
    case "(a*){2}"       => "(a*){2}".regex
    case "(a?){2}"       => "(a?){2}".regex
    case _               => "a{2,3}b{1,2}".regex
  }

  private val inputs: List[String] = {
    val out = scala.collection.mutable.ListBuffer.empty[String]
    def rec(s: String, n: Int): Unit = {
      out += s
      if (n > 0) { rec(s + "a", n - 1); rec(s + "b", n - 1) }
    }
    rec("", 4)
    out.toList.distinct
  }

  it should "agree with java on matches and capture spans for every short input" in {
    patterns.foreach { re =>
      val jp = scala.util.Try(java.util.regex.Pattern.compile(re))
      jp.foreach { p =>
        val rt = oregano.Regex.runtimeEngine(re)
        val st = staged(re)
        val diffs = scala.collection.mutable.ListBuffer.empty[String]

        inputs.foreach { in =>
          val m = p.matcher(in)
          val expected = m.matches()

          if (rt.matches(in) != expected)
            diffs += s"runtime matches '$in': got ${rt.matches(in)}, java $expected"
          if (st.matches(in) != expected)
            diffs += s"staged matches '$in': got ${st.matches(in)}, java $expected"

          // spans only where there is a match to describe
          if (expected) {
            val jspans = (0 to m.groupCount).flatMap(i => List(m.start(i), m.end(i))).toList
            def spansOf(r: Regex[?]): Option[List[Int]] =
              scala.util.Try(r.matchesWithCaps(in)).toOption.flatten.map(_.toList)
            val gotRt = spansOf(rt)
            val gotSt = spansOf(st)
            if (gotRt != Some(jspans))
              diffs += s"runtime spans '$in': got $gotRt, java $jspans"
            if (gotSt != Some(jspans))
              diffs += s"staged spans '$in': got $gotSt, java $jspans"
          }
        }

        assert(diffs.isEmpty, s"$re disagrees on ${diffs.size} cases:\n  " + diffs.take(6).mkString("\n  "))
      }
    }
  }
}
