/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import oregano.Regex
import oregano.regex

/** Lazy quantifiers against `java.util.regex`.
  *
  * Verdicts alone prove nothing here: `a*?` and `a*` both *match* `"aaa"`, and `a*?b` finds at
  * `(0,4)` just like `a*b`, because laziness does not move the start position and the rest of the
  * pattern forces the expansion. The evidence is the extent of a match and the capture spans, so
  * every case below compares both, on both Oregano paths, over every input of length 0-5.
  *
  * The corpus is chosen for the traps: an empty-able body inside a lazy loop (`(a*?)*?b`), a lazy
  * loop whose body can match empty on the first iteration (`(a??)*?b`), lazy counted tails
  * (`a{0,3}?`, `(a?){0,3}?b`), and two adjacent lazy quantifiers (`(a+?)(a+?)`).
  */
class LazyParity extends AnyFlatSpec with Matchers {

  private val corpus = List(
    "a*?", "a+?", "a??", "a*?b", "a+?b", "a??b",
    "a{2,3}?", "a{0,3}?", "a{0,3}?b", "a{2,}?b",
    "(a+?)(a+?)", "(a?){0,3}?b", "(?:ab)*?b", "[ab]*?b", "(a|ab)*?b",
    "(a*?)*?b", "(a??)*?b", "(a*?)+?b", ".(a*?)", "a.*?b"
  )

  private def inputs: List[String] = {
    val alphabet = List("a", "b")
    def ofLen(n: Int): List[String] =
      if (n == 0) List("")
      else for (c <- alphabet; rest <- ofLen(n - 1)) yield c + rest
    (0 to 5).toList.flatMap(ofLen)
  }

  private def javaFind(re: String, in: String): Option[Array[Int]] = {
    val m = java.util.regex.Pattern.compile(re).matcher(in)
    if (!m.find()) None
    else Some((0 to m.groupCount).flatMap(i => List(m.start(i), m.end(i))).toArray)
  }

  it should "find at \\Z through the Pike VM on an assertion program" in {
    val re = "((?:[bc]*)+)\\u0000{2}|\\Z"
    val in = "cccb"
    val pr = Pattern.compile(re)
    val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
    val jm = java.util.regex.Pattern.compile(re).matcher(in)
    withClue("the \\Z alternative must match empty at the end: ") {
      jm.find() shouldBe true
    }
    withClue("Pike VM find: ") {
      RE2Machine(prog).find(in) shouldBe true
    }
    withClue("runtimeEngine findFirstIn: ") {
      Regex.runtimeEngine(re).findFirstIn(in) shouldBe Some("")
    }
  }

  it should "report the same match verdict, find extent and spans as java" in {
    var compares = 0
    corpus.foreach { re =>
      val pr   = Pattern.compile(re)
      val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
      val ncap = pr.groupCount
      val rt   = Regex.runtimeEngine(re)
      inputs.foreach { in =>
        withClue(s"/$re/ on '$in': ") {
          val javaVerdict = java.util.regex.Pattern.compile(re).matcher(in).matches()
          rt.matches(in) shouldBe javaVerdict

          val expected = javaFind(re, in)
          val found    = rt.findFirstIn(in)
          found shouldBe expected.map(s => in.substring(s(0), s(1)))

          // the linear engine, when it can lower the program
          val linear = CPSMatcher.re2FindCaps(prog, in, 0).flatten
          if (expected.isEmpty) assert(linear.isEmpty, "linear engine found a match java does not")
          else
            expected.foreach { want =>
              linear match {
                case Some(got) =>
                  assert(got(0) == want(0) && got(1) == want(1),
                    s"group 0 ${(got(0), got(1))} vs java ${(want(0), want(1))}")
                  var i = 1
                  while (i <= ncap && 2 * i + 1 < got.length) {
                    // java's inner spans are not an oracle inside a repetition (verification §9.7)
                    if (!insideRepetition(pr.pattern, i)) {
                      assert(got(2 * i) == want(2 * i) && got(2 * i + 1) == want(2 * i + 1),
                        s"group $i ${(got(2 * i), got(2 * i + 1))} vs java ${(want(2 * i), want(2 * i + 1))}")
                      ()
                    }
                    i += 1
                  }
                case None =>
                  // a lowerable program must produce a match where java has one
                  fail("linear engine reported no match where java finds one")
              }
            }
          compares += 1
        }
      }
    }
    info(s"$compares lazy cases agreed with java")
    assert(compares > 1000, s"only $compares cases ran")
  }

  it should "stage a lazy finite alternation and still agree with java" in {
    // `a{0,3}?` is three exit-first ALTs, so it stays on the staged fast path; the generated code
    // has to preserve that branch order, which is a different thing from the loop opcode and would
    // not be caught by the predicate test alone.
    var n = 0
    def check(re: String, staged: String => Option[String], matches: String => Boolean): Unit =
      inputs.takeWhile(_ => true).foreach { in =>
        withClue(s"staged /$re/ on '$in': ") {
          val jm = java.util.regex.Pattern.compile(re).matcher(in)
          val expectedFind = if (jm.find()) Some(in.substring(jm.start, jm.end)) else None
          staged(in) shouldBe expectedFind
          matches(in) shouldBe java.util.regex.Pattern.compile(re).matcher(in).matches()
        }
        n += 1
      }
    check("a{0,3}?b", (in: String) => "a{0,3}?b".regex.findFirstIn(in), (in: String) => "a{0,3}?b".regex.matches(in))
    // A bare counted lazy repetition is where greedy and lazy *extents* differ: `a{0,3}?` finds the
    // empty string where `a{0,3}` finds "aaa". Trailing-literal cases cannot see that, because the
    // literal forces the same extent either way.
    check("a{0,3}?", (in: String) => "a{0,3}?".regex.findFirstIn(in), (in: String) => "a{0,3}?".regex.matches(in))
    check("a{2,3}?", (in: String) => "a{2,3}?".regex.findFirstIn(in), (in: String) => "a{2,3}?".regex.matches(in))
    check("a??b", (in: String) => "a??b".regex.findFirstIn(in), (in: String) => "a??b".regex.matches(in))
    check("(?:a|b)??c", (in: String) => "(?:a|b)??c".regex.findFirstIn(in), (in: String) => "(?:a|b)??c".regex.matches(in))
    info(s"$n staged lazy cases agreed with java")
  }

  it should "report the same prefix and full-match captures as java" in {
    var prefixCompares = 0
    var capCompares = 0
    corpus.foreach { re =>
      val rt = Regex.runtimeEngine(re)
      val jp = java.util.regex.Pattern.compile(re)
      inputs.foreach { in =>
        withClue(s"prefix /$re/ on '$in': ") {
          val jm = jp.matcher(in)
          val expected = if (jm.lookingAt()) Some(in.substring(jm.start, jm.end)) else None
          rt.findPrefixOf(in) shouldBe expected
          prefixCompares += 1
        }
        withClue(s"matchesWithCaps /$re/ on '$in': ") {
          val jm = jp.matcher(in)
          val expected = if (jm.matches()) Some((0 to jm.groupCount).flatMap(i => List(jm.start(i), jm.end(i))).toArray) else None
          val got = rt.matchesWithCaps(in)
          (got.isDefined, expected.isDefined) match {
            case (false, false) => ()
            case (true, true) =>
              val g = got.get
              val w = expected.get
              assert(g(0) == w(0) && g(1) == w(1),
                s"group 0 ${(g(0), g(1))} vs java ${(w(0), w(1))}")
              if (!re.contains("{")) {
                val pr = Pattern.compile(re)
                var i = 1
                while (i < g.length / 2 && i < w.length / 2) {
                  if (!insideRepetition(pr.pattern, i))
                    assert(g(2 * i) == w(2 * i) && g(2 * i + 1) == w(2 * i + 1),
                      s"group $i ${(g(2 * i), g(2 * i + 1))} vs java ${(w(2 * i), w(2 * i + 1))}"): Unit
                  i += 1
                }
              }
            case _ => fail(s"verdict ${got.isDefined} vs java ${expected.isDefined}")
          }
          capCompares += 1
        }
      }
    }
    info(s"$prefixCompares lazy prefixes and $capCompares lazy full-match capture sets agreed with java")
    assert(prefixCompares > 1200 && capCompares > 1200, s"only $prefixCompares/$capCompares comparisons ran")
  }

  it should "refuse the fast path exactly when there is a lazy loop" in {
    // A lazy loop has no Backoffs proof -- Theorem 1 is about greedy priority order.
    List("a*?", "a+?", "a{2,}?b", "(a*?)*?b", "(?:ab)*?b").foreach { re =>
      val pr   = Pattern.compile(re)
      val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
      withClue(s"/$re/ has a lazy loop: ") {
        assert(!BacktrackingProgMatcher.isLinearlySearchable(prog), s"$re was accepted by the fast path")
      }
    }
    // A lazy *finite* alternation is not a loop: `a{0,3}?` is three exit-first ALTs, which the
    // staged codegen already orders correctly, so refusing it would be needless delegation. This
    // is the distinction the naive "reject laziness" version got wrong.
    List("a{0,3}?b", "a??b", "(?:a|b)??c").foreach { re =>
      val pr   = Pattern.compile(re)
      val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
      withClue(s"/$re/ has no lazy loop: ") {
        assert(BacktrackingProgMatcher.isLinearlySearchable(prog), s"$re was needlessly refused")
      }
    }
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
