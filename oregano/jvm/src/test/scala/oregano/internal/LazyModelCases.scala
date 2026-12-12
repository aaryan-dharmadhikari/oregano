/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import oregano.Regex
import scala.util.Try

/** Adversarial lazy cases suggested by three independent model reviews, plus every string of
  * length 0-6 over `{a,b,c}` for each suggested pattern, plus the exact inputs the models gave.
  *
  * They are separate from `LazyParity` because this is the corpus most likely to find a bug: nested
  * lazy quantifiers, captures on both sides of a lazy loop, alternations of different widths after
  * one, and lazy bodies that can match empty. The public paths use `Regex.runtimeEngine`;
  * `Regex.runtime` is the JDK-backed fallback and would compare java against itself.
  */
class LazyModelCases extends AnyFlatSpec with Matchers {

  private val modelCases: List[(String, String)] = List(
    ("(a+?)(a+?)b", "aaaaab"),
    ("((?:aa|a)+?)(a*?)b", "aaaaab"),
    ("(?:(a)b|a)+?b", "aaab"),
    ("a*?(?:(a)b|a)c", "aac"),
    ("(a*?){2}b", "ab"),
    ("(a*?){3}b", "aaab"),
    ("(a+?)+?b", "aaaaab"),
    ("((a+?)b)+?c", "ababc"),
    ("(a{1,2}?){2,3}?b", "aaaaab"),
    ("(a{0,2}?)+?b", "aaaaab"),
    ("((a)??)+?b", "aaab"),
    ("((?:a{0}))*?b", "ab"),
    ("a*?(a|aa)", "aaa"),
    ("a*?(aa|a)", "aaa"),
    ("a*?(aaa|aa)b", "aaaab"),
    ("a|a*?", "a"),
    ("abc|a.*?", "abc"),
    ("a.*?b|a", "aab"),
    ("a.*?b|a", "aac"),
    ("a.*?|ab", "ab"),
    ("(a*?)(a+?)(b)", "aaab"),
    ("(a+?)(a*?)(b)", "aaab"),
    ("(a*?)(a?)(b)", "aaab"),
    ("((a)*?)(b)", "aaab"),
    ("((aa)|(a))*?(b)", "aaab"),
    ("(a*?)(ab|a)b", "aaab"),
    ("(a*?)(a|aa)b", "aaab"),
    ("(a+?)(aa|a)b", "aab"),
    ("(a+?)(ab|a)b", "aaab"),
    ("((a*?)+?)(b)", "aaab"),
    ("((a+?)*?)(b)", "aaab"),
    ("((a*)*?)(b)", "aaab"),
    ("(|a)*?b", "aaab"),
    ("(a|)*?b", "aaa"),
    ("(a*?){0,3}?b", "aaab"),
    ("(a*){0,3}?b", "aaab"),
    ("(a*?b*?)*?b", "aaabbb"),
    ("a*?b|aa", "aaab"),
    ("(a*?)(ab)|aab", "aaab"),
    ("(a*?)(b*?)(b)", "aaabbb"),
    ("(a*?)(b)", "caaab"),
    ("(a+?)(a*?)b", "aaaab"),
    ("(a*?)(a+?)b", "aaaab"),
    ("((a)|(aa))*?b", "aaaab"),
    ("((a)|(aa))*?(b|ab)c", "aaaabc"),
    ("((a)|(aa)){2,4}?b", "aaaaaab"),
    ("(a+?)+?b", "aaaab"),
    ("((a|aa)+?)+?b", "aaaaab"),
    ("((a??)+?)*?b", "aaaab"),
    ("(a*?)(b??)", "baab"),
    ("a*?(ab|a)b", "aaabb"),
    ("a*?(a|ab)b", "aaabb"),
    ("a+?(ab|b)c", "aaaabc"),
    ("a+?(b|ab)c", "aaaabc"),
    ("(a??)*?bc", "aaaabc"),
    ("(a{0,2}?)*?bc", "aaaabc"),
    ("(a??){0,4}?bc", "aaaabc"),
    ("a+?c", "abac"),
    ("a{0,3}?c", "aaaac"),
    (".*?b", "caaab")
  )

  private val patterns: List[String] = List(
    "((?:aa|a)+?)(a*?)b",
    "((?:a{0}))*?b",
    "((a)*?)(b)",
    "((a)??)+?b",
    "((a)|(aa))*?(b|ab)c",
    "((a)|(aa))*?b",
    "((a)|(aa)){2,4}?b",
    "((a*)*?)(b)",
    "((a*?)+?)(b)",
    "((a+?)*?)(b)",
    "((a+?)b)+?c",
    "((a??)+?)*?b",
    "((aa)|(a))*?(b)",
    "((a|aa)+?)+?b",
    "(?:(a)b|a)+?b",
    "(a*){0,3}?b",
    "(a*?)(a+?)(b)",
    "(a*?)(a+?)b",
    "(a*?)(a?)(b)",
    "(a*?)(ab)|aab",
    "(a*?)(ab|a)b",
    "(a*?)(a|aa)b",
    "(a*?)(b)",
    "(a*?)(b*?)(b)",
    "(a*?)(b??)",
    "(a*?){0,3}?b",
    "(a*?){2}b",
    "(a*?){3}b",
    "(a*?b*?)*?b",
    "(a+?)(a*?)(b)",
    "(a+?)(a*?)b",
    "(a+?)(a+?)b",
    "(a+?)(aa|a)b",
    "(a+?)(ab|a)b",
    "(a+?)+?b",
    "(a??)*?bc",
    "(a??){0,4}?bc",
    "(a{0,2}?)*?bc",
    "(a{0,2}?)+?b",
    "(a{1,2}?){2,3}?b",
    "(a|)*?b",
    "(|a)*?b",
    ".*?b",
    "a*?(?:(a)b|a)c",
    "a*?(aaa|aa)b",
    "a*?(aa|a)",
    "a*?(ab|a)b",
    "a*?(a|aa)",
    "a*?(a|ab)b",
    "a*?b|aa",
    "a+?(ab|b)c",
    "a+?(b|ab)c",
    "a+?c",
    "a.*?b|a",
    "a.*?|ab",
    "abc|a.*?",
    "a{0,3}?c",
    "a|a*?"
  )

  private def inputs: List[String] = {
    val alphabet = List("a", "b", "c")
    def ofLen(n: Int): List[String] =
      if (n == 0) List("")
      else for (c <- alphabet; rest <- ofLen(n - 1)) yield c + rest
    (0 to 6).toList.flatMap(ofLen)
  }

  private def javaFind(re: String, in: String): Option[Array[Int]] = {
    val m = java.util.regex.Pattern.compile(re).matcher(in)
    if (!m.find()) None
    else Some((0 to m.groupCount).flatMap(i => List(m.start(i), m.end(i))).toArray)
  }

  private def allCases: List[(String, String)] = modelCases ++ patterns.flatMap(p => inputs.map(p -> _))

  it should "match java verdicts, find extents and spans on both engines" in {
    var compares = 0
    allCases.distinct.filter { case (re, _) => Try(Pattern.compile(re)).isSuccess }.foreach { case (re, in) =>
      val pr = Pattern.compile(re)
      val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
      val rt = Regex.runtimeEngine(re)
      val jm = java.util.regex.Pattern.compile(re).matcher(in)
      withClue(s"/$re/ on '$in': ") {
        rt.matches(in) shouldBe jm.matches()
        val expected = javaFind(re, in)
        rt.findFirstIn(in) shouldBe expected.map(s => in.substring(s(0), s(1)))

        val paths = List(
          "re2" -> CPSMatcher.re2FindCaps(prog, in, 0).flatten,
          "cps" -> CPSMatcher.findCaps(pr.pattern, pr.groupCount, in, 0)
        )
        paths.foreach { case (name, got) =>
          if (expected.isEmpty) assert(got.isEmpty, s"$name found a match java does not")
          else
            (got, expected) match {
              case (Some(g), Some(want)) =>
                withClue(s"$name group 0: ") {
                  assert(g(0) == want(0) && g(1) == want(1),
                    s"${(g(0), g(1))} vs java ${(want(0), want(1))}")
                }
                var i = 1
                while (i < jm.groupCount + 1 && 2 * i + 1 < g.length) {
                  // A counted repetition is *expanded*, so its captures appear more than once
                  // in the compiled AST and no longer look nested under a `Rep0`. java's spans
                  // for a repeated capture are not an oracle (verification §9.7), so for any
                  // pattern with a counted repetition only group 0 is compared. Direct lazy
                  // alternation (the point of this corpus) is still checked.
                  if (!re.contains("{") && !insideRepetition(pr.pattern, i))
                    assert(g(2 * i) == want(2 * i) && g(2 * i + 1) == want(2 * i + 1),
                      s"$name group $i ${(g(2 * i), g(2 * i + 1))} vs java ${(want(2 * i), want(2 * i + 1))}"): Unit
                  i += 1
                }
              case (None, Some(_)) => fail(s"$name found no match where java finds one")
              case _ => ()
            }
        }
        compares += 1
      }
    }
    info(s"$compares model-suggested lazy cases agreed with java")
    info(s"patterns Oregano cannot parse: ${patterns.filterNot(re => Try(Pattern.compile(re)).isSuccess)}")
    assert(compares > 50000, s"only $compares cases ran")
  }

  /** Whether group `g` sits inside a repetition (see docs/verification.md §9.7). */
  private def insideRepetition(p: Pattern, g: Int): Boolean = {
    var found = false
    def walk(p: Pattern, inRep: Boolean): Unit = p match {
      case Pattern.Capture(idx, inner) =>
        if (inRep && idx == g) found = true
        walk(inner, inRep)
      case Pattern.Cat(ps)           => ps.foreach(walk(_, inRep))
      case Pattern.Alt(l, r)         => walk(l, inRep); walk(r, inRep)
      case Pattern.Rep0(inner, _, _) => walk(inner, true)
      case _                         => ()
    }
    walk(p, false)
    found
  }
}
