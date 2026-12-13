/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers.*

import parsley.Success

import java.util.regex.{Pattern as JPattern}

/** Differential test for the zero-width anchors `^ $ \b \B \A \z \Z` (unit U3), against
  * `java.util.regex` on JDK 21 as the oracle. Every (pattern, input) pair is checked in both
  * modes java distinguishes:
  *
  *   - full match: `Matcher.matches()`, i.e. the match must start at 0 and end at the end;
  *   - search: `Matcher.find()`, i.e. any start position and any end are acceptable.
  *
  * and against both runtime paths that must agree: `BacktrackVM` (over the `Prog` IR) and
  * `CPSMatcher` (over `Pattern`). The engines are compiled once per pattern.
  */
class AnchorParityTests extends AnyFlatSpec {
  import parsers.*
  import Regex.*

  private final class Engines(re: String) {
    private val jp = JPattern.compile(re)
    private val pr = Pattern.compile(re)
    private val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)

    def jMatches(in: CharSequence): Boolean = jp.matcher(in).matches()
    def jFind(in: CharSequence): Boolean = jp.matcher(in).find()

    def vmMatches(in: CharSequence): Boolean = BacktrackVM.matches(prog, in)
    def vmFind(in: CharSequence): Boolean = BacktrackVM.find(prog, in)

    def cpsMatches(in: CharSequence): Boolean = CPSMatcher.matches(pr.pattern, pr.groupCount, in)
    def cpsFind(in: CharSequence): Boolean = CPSMatcher.find(pr.pattern, pr.groupCount, in)
  }

  // no `\uXXXX` in the source: the interesting characters are built from their code points
  private def esc(s: String): String = {
    val sb = new StringBuilder
    for (c <- s) {
      if (c == '\n') sb.append("\\n")
      else if (c == '\r') sb.append("\\r")
      else if (c == '\t') sb.append("\\t")
      else if (c.toInt < 0x20 || c.toInt > 0x7e) sb.append(f"\\u${c.toInt}%04x")
      else sb.append(c)
    }
    sb.toString
  }

  private val nel  = 0x0085.toChar.toString
  private val ls   = 0x2028.toChar.toString
  private val ps   = 0x2029.toChar.toString
  private val eacc = 0x00e9.toChar.toString

  private val patterns = Seq(
    "^a", "a$", "^abc$", "^$", "\\bcat\\b", "\\Bcat", "\\Acat", "cat\\z", "cat\\Z",
    "^a|b$", "(^a)+", "(^a|b)+", "^", "$", "\\b", "\\B", "a\\bb", "\\A", "\\z", "\\Z",
    "^a$|^b$", "a\\B"
  )

  private val inputs = Seq(
    "", "a", "b", "cat", "a cat", "cat\n", "a\r\nb", ls, "ab", "a_b",
    "a\n", "a\r\n", "a\r", "a" + nel, "a" + ls, "a" + ps, "a\nb", "b\na", "xa\n",
    "a b", "cat\r\n", "a\n\n", "\n", "\r", "\r\n", "a\rb"
    // Deliberately no non-ASCII input here: java's own `\b` changed answer for a non-ASCII
    // letter between the JDKs this repo builds on (temurin 11 says `\b` matches in "é",
    // temurin 21 does not), so it is not an oracle a parity test can be written against. The
    // divergence is pinned instead, in `\b and \B are ASCII-word boundaries` below.
  )

  for (re <- patterns) {
    it should s"agree with java on '$re' for full match and find" in {
      val e = new Engines(re)
      var checked = 0
      for (in <- inputs) {
        val m = e.jMatches(in)
        withClue(s"$re.matches('${esc(in)}'): VM=${e.vmMatches(in)} CPS=${e.cpsMatches(in)} java=$m") {
          e.vmMatches(in) shouldBe m
          e.cpsMatches(in) shouldBe m
        }
        val f = e.jFind(in)
        withClue(s"$re.find('${esc(in)}'): VM=${e.vmFind(in)} CPS=${e.cpsFind(in)} java=$f") {
          e.vmFind(in) shouldBe f
          e.cpsFind(in) shouldBe f
        }
        checked += 1
      }
      info(s"$re: $checked inputs agreed, both modes, both engines")
    }
  }

  it should "parse every anchor to its Regex node" in {
    regex.parse("^") shouldBe Success(Cat(List(LineStart)))
    regex.parse("$") shouldBe Success(Cat(List(LineEnd)))
    regex.parse("\\b") shouldBe Success(Cat(List(WordBoundary)))
    regex.parse("\\B") shouldBe Success(Cat(List(NonWordBoundary)))
    regex.parse("\\A") shouldBe Success(Cat(List(InputStart)))
    regex.parse("\\z") shouldBe Success(Cat(List(InputEnd)))
    regex.parse("\\Z") shouldBe Success(Cat(List(InputEndSansFinal)))
    // `^`/`$` are keywords, not literals, and `\b` is not a character escape
    regex.parse("^a$") shouldBe Success(Cat(List(LineStart, Lit('a'.toInt), LineEnd)))
    regex.parse("a\\bb") shouldBe Success(Cat(List(Lit('a'.toInt), WordBoundary, Lit('b'.toInt))))
    regex.parse("(^a)+") shouldBe Success(
      Cat(List(Rep1(Capture(Cat(List(LineStart, Lit('a'.toInt)))))))
    )
  }

  it should "lower each anchor to EMPTY_WIDTH with its documented code" in {
    val codes = Seq(
      "^" -> 1, "$" -> 2, "\\b" -> 4, "\\B" -> 8, "\\A" -> 16, "\\z" -> 32, "\\Z" -> 64
    )
    for ((re, code) <- codes) {
      val pr = Pattern.compile(re)
      val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
      val inst = prog.getInst(prog.start)
      withClue(s"$re:") {
        inst.op shouldBe InstOp.EMPTY_WIDTH
        inst.arg shouldBe code
      }
    }
  }

  it should "answer \\b and \\B with ASCII word semantics, whatever java does" in {
    // RE2 and this engine both define a word character as `[A-Za-z0-9_]`. java's `\b` asks
    // `Character.isLetterOrDigit`, so it counts é as a word character -- and by JDK 21 it no
    // longer does, which is why the parity corpus above cannot contain a non-ASCII input.
    // What must not drift is *our* answer.
    val e = new Engines("\\b")
    e.vmFind(eacc) shouldBe false
    e.cpsFind(eacc) shouldBe false
    val b = new Engines("\\B")
    b.vmFind(eacc) shouldBe true
    b.cpsFind(eacc) shouldBe true
  }

  it should "match (\\A|z){2} against 'z', where java does not" in {
    // java hoists `Begin` out of the quantified group and then rejects the match; RE2 semantics
    // (and python3's re) fill the two iterations as `\\A` then `z`, which is what we do. Pinned
    // rather than excluded silently: this divergence was once mistaken for a regression caused
    // by an unrelated change, because it only appeared under a fresh ScalaCheck seed.
    val e = new Engines("(\\A|z){2}")
    e.vmMatches("z") shouldBe true
    e.cpsMatches("z") shouldBe true
    e.jMatches("z") shouldBe false // java's answer, asserted so a JDK change is noticed
  }
}
