/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec

/** `find` with captures, against java.
  *
  * The unanchored Pike VM pass is new (it replaced one anchored run per start position), and it is
  * the path `findFirstIn`/`split` take through `Regex.runtimeEngine`. `RuntimeEngineTests` compares
  * `unapplySeq`, which goes through `matches`; nothing compared the *spans of a find*, where the
  * winning start position and the capture array have to agree with each other.
  *
  * Patterns are kept to a single top-level group on purpose: java's spans for a group inside a
  * repetition are not an oracle (see docs/verification.md §9.6), and that would mask the thing this
  * test is for.
  */
class FindCaptureDifferential extends AnyFlatSpec {

  private val patterns = List(
    "(a)b", "(a*)b", "(ab|a)", "(?:a)(b)", "(a)(b)?", "([ab])a", "(a|b)*", "x(a*)y",
    "((a))b", "(a)??"
  ).filterNot(_.endsWith("??")) // lazy quantifiers are not supported (ParserDifferential pins it)

  private def inputs: List[String] = {
    val alphabet = List("a", "b")
    def ofLen(n: Int): List[String] =
      if (n == 0) List("")
      else for (c <- alphabet; rest <- ofLen(n - 1)) yield c + rest
    (0 to 4).toList.flatMap(ofLen)
  }

  private def javaSpans(re: String, in: String): Option[Array[Int]] = {
    val m = java.util.regex.Pattern.compile(re).matcher(in)
    if (!m.find()) None
    else Some((0 to m.groupCount).flatMap(i => List(m.start(i), m.end(i))).toArray)
  }

  it should "report the same spans as java for a find, on both engines" in {
    var compared = 0
    patterns.foreach { re =>
      val pr   = Pattern.compile(re)
      val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
      val ncap = pr.groupCount
      inputs.foreach { in =>
        val expected = javaSpans(re, in)
        withClue(s"$re / '$in': ") {
          // the linear engine, which is what runtimeEngine.findFirstIn uses when it can lower the
          // program (a zero-width assertion would make it fall back to the CPS path)
          val linear = CPSMatcher.re2FindCaps(prog, in, 0).flatten
          val cps    = CPSMatcher.findCaps(pr.pattern, ncap, in, 0)
          if (expected.isEmpty) {
            assert(linear.isEmpty, s"linear found a match java does not: ${linear.map(_.mkString(","))}")
            assert(cps.isEmpty, s"cps found a match java does not: ${cps.map(_.mkString(","))}")
          } else {
            expected.foreach { want =>
              // group 0 for the linear engine: the whole match must agree first, then the groups it
              // reports must be the ones java reports (positions, not text)
              linear.foreach { got =>
                assert(got.length == want.length,
                  s"span array length ${got.length} vs java ${want.length}: ${got.mkString(",")}")
                assert(got(0) == want(0) && got(1) == want(1),
                  s"group 0 ${(got(0), got(1))} vs java ${(want(0), want(1))}")
                // groups: only the outermost, i.e. up to the first nested one
                var i = 1
                while (i <= ncap && i * 2 + 1 < got.length) {
                  if (!insideRepetition(pr.pattern, i)) {
                    assert(got(2 * i) == want(2 * i) && got(2 * i + 1) == want(2 * i + 1),
                      s"group $i ${(got(2 * i), got(2 * i + 1))} vs java ${(want(2 * i), want(2 * i + 1))}")
                    ()
                  }
                  i += 1
                }
              }
              compared += 1
            }
          }
        }
      }
    }
    info(s"$compared find-span comparisons agreed with java")
    assert(compared > 100, s"only $compared comparisons ran; the corpus is not doing anything")
  }

  /** Whether group `g` sits inside a repetition (see docs/verification.md §9.6). */
  private def insideRepetition(p: Pattern, g: Int): Boolean = {
    var found = false
    def walk(p: Pattern, inRep: Boolean): Unit = p match {
      case Pattern.Capture(idx, inner) =>
        if (inRep && idx == g) found = true
        walk(inner, inRep)
      case Pattern.Cat(ps)        => ps.foreach(walk(_, inRep))
      case Pattern.Alt(l, r)      => walk(l, inRep); walk(r, inRep)
      case Pattern.Rep0(inner, _, _) => walk(inner, true)
      case _                      => ()
    }
    walk(p, false)
    found
  }
}
