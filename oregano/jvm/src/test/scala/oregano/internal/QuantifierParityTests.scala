/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers.*

import parsley.{Success, Failure}

import java.util.regex.Pattern as JPattern

/** Unit U2: the greedy quantifiers `?`, `{n}`, `{n,}`, `{n,m}`, end to end.
  *
  * `java.util.regex` (JDK 21) is the oracle: for every pattern below and every short input we
  * compare the whole-match verdict of both Oregano engines (the runtime CPS matcher over
  * `Pattern`, and the explicit-stack BacktrackVM over the compiled `Prog`) against
  * `Matcher.matches()`. The counted forms are lowered by *expansion*, so the thing most likely to
  * go wrong is capture numbering (`(a){3}` must be ONE group, last iteration winning) -- hence the
  * group-count and group-span comparisons too.
  *
  * This suite lives in the JVM-only test tree because `java.util.regex` does not exist on
  * Scala.js/Native.
  */
class QuantifierParityTests extends AnyFlatSpec {
  import parsers.*
  import Regex.*

  private def allStrings(alphabet: String, maxLen: Int): Seq[String] = {
    val chars = alphabet.map(_.toString)
    def go(len: Int): Seq[String] =
      if (len == 0) Seq("")
      else for { p <- go(len - 1); c <- chars } yield p + c
    (0 to maxLen).flatMap(go)
  }

  // ── 1. parser ──

  "the parser" should "parse greedy `?` as Opt" in {
    regex.parse("a?") shouldBe Success(Cat(List(Opt(Lit('a'.toInt)))))
    regex.parse("ab?") shouldBe Success(Cat(List(Lit('a'.toInt), Opt(Lit('b'.toInt)))))
    regex.parse("a?b") shouldBe Success(Cat(List(Opt(Lit('a'.toInt)), Lit('b'.toInt))))
    regex.parse("(ab)?") shouldBe Success(
      Cat(List(Opt(Capture(Cat(List(Lit('a'.toInt), Lit('b'.toInt)))))))
    )
    regex.parse("(a|b)?c") shouldBe Success(
      Cat(
        List(
          Opt(Capture(Alt(Cat(List(Lit('a'.toInt))), Cat(List(Lit('b'.toInt)))))),
          Lit('c'.toInt)
        )
      )
    )
  }

  they should "parse `{n}` as Exactly" in {
    regex.parse("a{3}") shouldBe Success(Cat(List(Exactly(Lit('a'.toInt), 3))))
    regex.parse("a{0}") shouldBe Success(Cat(List(Exactly(Lit('a'.toInt), 0))))
    regex.parse("a{01}") shouldBe Success(Cat(List(Exactly(Lit('a'.toInt), 1))))
    regex.parse("a{65535}") shouldBe Success(Cat(List(Exactly(Lit('a'.toInt), 65535))))
  }

  they should "parse `{n,}` as AtLeast" in {
    regex.parse("a{2,}") shouldBe Success(Cat(List(AtLeast(Lit('a'.toInt), 2))))
    regex.parse("a{0,}") shouldBe Success(Cat(List(AtLeast(Lit('a'.toInt), 0))))
  }

  they should "parse `{n,m}` as Between" in {
    regex.parse("a{1,3}") shouldBe Success(Cat(List(Between(Lit('a'.toInt), 1, 3))))
    regex.parse("a{0,2}") shouldBe Success(Cat(List(Between(Lit('a'.toInt), 0, 2))))
    regex.parse("a{2,2}") shouldBe Success(Cat(List(Between(Lit('a'.toInt), 2, 2))))
    regex.parse("(a|b){2,3}c") shouldBe Success(
      Cat(
        List(
          Between(Capture(Alt(Cat(List(Lit('a'.toInt))), Cat(List(Lit('b'.toInt))))), 2, 3),
          Lit('c'.toInt)
        )
      )
    )
  }

  they should "reject malformed counted repetitions" in {
    // a `{` not followed by a digit is a Java "Illegal repetition": `{` is a key character, so it
    // can never be a literal, and these must not silently parse as something else.
    for (re <- Seq("a{", "a{}", "a{x}", "a{,3}", "a{-1}", "a{ 2}", "a{b}")) {
      withClue(re) { regex.parse(re) shouldBe a[Failure[?]] }
      info(s"$re => ${regex.parse(re).toEither.left.map(_.toString)}")
    }
    // missing `}` / trailing junk / out-of-order bounds / too-large counts
    for (re <- Seq("a{2", "a{2 ", "a{2b}", "a{1,3,5}", "a{2,1}", "a{3,2}", "a{2,-3}", "a{65536}", "a{70000}")) {
      withClue(re) { regex.parse(re) shouldBe a[Failure[?]] }
    }
    // lazy counted forms parse as a `Lazy` wrapper around the counted repetition -- never as the
    // greedy `(a{2,3})?`, which would accept "a" (LazyParity checks the semantics against java)
    regex.parse("a{2,3}?").map(_.toString) shouldBe
      Success("Cat(List(Lazy(Between(Lit(97),2,3))))")
  }

  // ── 2. differential against java.util.regex ──

  private val patterns = Seq(
    "a?", "ab?", "(ab)?", "a?b", "(a|b)?c", "a{3}", "a{2,}", "a{1,3}", "a{0,2}", "(ab){2}", "(a){2}",
    "(a|b){2,3}c", "a{0}", "(a{2}){3}", "(a*){2}", "a{3}b{2}"
  )

  // every string over "abc" up to length 5, plus a few longer hand-written ones
  private val inputs: Seq[String] = allStrings("abc", 5) ++ Seq(
    "aaaaaa", "aaaaaaa", "ababab", "abababab", "abcabc", "abcabcabc", "aaabbb", "aabbb", "abbb",
    "bbbbbb", "cccccc", "abccba", "ba", "baaab"
  )

  private def javaCaps(jp: JPattern, in: String): Option[List[Int]] = {
    val m = jp.matcher(in)
    if (m.matches()) Some((0 to m.groupCount).flatMap(i => List(m.start(i), m.end(i))).toList)
    else None
  }

  for (re <- patterns) {
    it should s"agree with java on every input for $re" in {
      val pr = Pattern.compile(re)
      val jp = JPattern.compile(re)

      // `PatternResult.groupCount` counts the whole match as group 0 (like java's slot layout),
      // so `groupCount - 1` must be java's `groupCount`: `(a){3}` is ONE group, not three.
      withClue(s"$re group count: ") { (pr.groupCount - 1) shouldBe jp.matcher("").groupCount() }

      val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
      val mismatches = scala.collection.mutable.ListBuffer.empty[String]
      for (s <- inputs) {
        val expected = javaCaps(jp, s)
        val viaCPS = CPSMatcher.matchesWithCaps(pr.pattern, pr.groupCount, s).map(_.toList)
        val viaVM = BacktrackVM.matches(prog, s)
        if (viaCPS != expected) mismatches += s"'$s': cps=$viaCPS java=$expected"
        if (viaVM != expected.isDefined) mismatches += s"'$s': vm=$viaVM java=${expected.isDefined}"
      }
      withClue(s"$re: ${mismatches.size}/${inputs.size} inputs disagreed with java.util.regex:\n  ${mismatches.take(12).mkString("\n  ")}\n") {
        mismatches shouldBe empty
      }
      info(s"$re: ${inputs.size} inputs matched java on verdict and capture spans")
    }
  }

  // The two cases the design hinges on: one group, span = the LAST iteration.
  it should "report (a){3} as a single group holding the last iteration" in {
    val pr = Pattern.compile("(a){3}")
    CPSMatcher.matchesWithCaps(pr.pattern, pr.groupCount, "aaa").map(_.toList) shouldBe
      javaCaps(JPattern.compile("(a){3}"), "aaa")
    CPSMatcher.matchesWithCaps(pr.pattern, pr.groupCount, "aaa").map(_.toList) shouldBe Some(List(0, 3, 2, 3))
    (pr.groupCount - 1) shouldBe 1
  }

  it should "report (a){1,2} as a single group holding the last iteration" in {
    val pr = Pattern.compile("(a){1,2}")
    CPSMatcher.matchesWithCaps(pr.pattern, pr.groupCount, "aa").map(_.toList) shouldBe
      javaCaps(JPattern.compile("(a){1,2}"), "aa")
    CPSMatcher.matchesWithCaps(pr.pattern, pr.groupCount, "aa").map(_.toList) shouldBe Some(List(0, 2, 1, 2))
    (pr.groupCount - 1) shouldBe 1
  }

  // The lowering invariants the brief cares about, checked structurally rather than by matching.
  "the lowering" should "compile the counted body once and reuse the same Pattern" in {
    // `(a){3}` -> Cat(List(Cat(List(Capture(1, a), Capture(1, a), Capture(1, a)))))
    val copies = Pattern.compile("(a){3}").pattern match {
      case Pattern.Cat(List(Pattern.Cat(ps))) => ps // the `term` wrapper around the quantified atom
      case Pattern.Cat(ps)                    => ps
      case other                              => fail(s"expected Cat, got $other")
    }
    copies should have size 3
    copies.foreach(_ should be theSameInstanceAs copies.head)
    // one group id, allocated once, written by every copy: java's "last iteration wins"
    copies.collect { case Pattern.Capture(idx, _) => idx } shouldBe List(1, 1, 1)
    (Pattern.compile("(a){3}").groupCount - 1) shouldBe 1
  }

  it should "collapse {0} and {0,0} to an empty Cat and keep the group id allocated" in {
    Pattern.compile("(a){0}").pattern shouldBe Pattern.Cat(List(Pattern.Cat(Nil)))
    Pattern.compile("(a){0,0}").pattern shouldBe Pattern.Cat(List(Pattern.Cat(Nil)))
    (Pattern.compile("(a){0}").groupCount - 1) shouldBe 1 // java agrees: group 1 exists but never matches
  }
}
