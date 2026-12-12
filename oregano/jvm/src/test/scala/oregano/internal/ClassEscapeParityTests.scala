/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers.*

import scala.util.Try

/** Table-driven differential tests for the character-class escapes against `java.util.regex`
  * (the same oracle `RegexPropertyTests` uses), as a full match over both runtime engines.
  *
  * Everything here is a one-line table entry rather than a hand-written expectation: the point
  * of this unit is behavioural parity with java, not agreement with numbers we typed in by hand,
  * so the expected verdict is always asked of the oracle rather than hard-coded.
  *
  * The runtime engines are driven through `Pattern.compile` (which needs a literal only for the
  * *staged* engines), so the patterns can stay strings in a table.
  */
class ClassEscapeParityTests extends AnyFlatSpec {

  /** The input pool: the characters the escapes are about, the empty string, and the awkward
    * edge cases (`""` needs care since it matches any `*`-loop).
    */
  private val inputs: List[String] = List(
    "", " ", "\t", "\n", "\r", "\r\n", "\u000b", "\f", "\u0085", "\u00a0", "\u1680", "\u180e",
    "\u2000", "\u200a", "\u202f", "\u205f", "\u2028", "\u2029", "\u3000",
    "A", "a", "z", "Z", "_", "0", "9", "5", "!", ".", "-", "*", "[", "]", "\\", "^", "&",
    "a.b", "[a-z]", "ab", "a1", "  ", "a b", "abc", "\u0000", "\u0001", "\u001b", "\u007f",
  )

  private def show(s: String): String =
    s.flatMap {
      case '\n' => "\\n"
      case '\r' => "\\r"
      case '\t' => "\\t"
      case c if c < 0x20 || c > 0x7e => f"\\u${c.toInt}%04x"
      case c => c.toString
    } match {
      case "" => "''"
      case s  => s"'$s'"
    }

  /** Compare both runtime engines with java over every input in `inputPool`. */
  private def agreesWithJava(re: String, inputPool: List[String] = inputs): Unit = {
    val oracle = Try(java.util.regex.Pattern.compile(re))
    withClue(s"java.util.regex rejects '$re': ${oracle.failed.map(_.getMessage).getOrElse("")}\n") {
      oracle.isSuccess shouldBe true
    }
    val pr = Pattern.compile(re)
    val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
    val pattern = oracle.get
    for (in <- inputPool) {
      val expected = pattern.matcher(in).matches()
      withClue(s"regex='$re' input=${show(in)} vm-vs-java: ") {
        BacktrackVM.matches(prog, in) shouldBe expected
      }
      withClue(s"regex='$re' input=${show(in)} cps-vs-java: ") {
        CPSMatcher.matches(pr.pattern, pr.groupCount, in) shouldBe expected
      }
    }
  }

  /** A pattern java rejects, which we must reject as well. */
  private def rejectedByBoth(re: String): Unit = {
    withClue(s"java accepts '$re', so this entry does not test a rejection: ") {
      Try(java.util.regex.Pattern.compile(re)).isSuccess shouldBe false
    }
    withClue(s"we accept '$re', but java rejects it: ") {
      Try(Pattern.compile(re)).isSuccess shouldBe false
      ()
    }
  }

  /** A pattern java accepts but this unit deliberately does not support (see the exclusion list
    * in `parser.scala`): recorded here so the gap is visible and does not silently change.
    */
  private def unsupportedByUs(re: String): Unit = {
    withClue(s"java rejects '$re', so it does not belong in the exclusion list: ") {
      Try(java.util.regex.Pattern.compile(re)).isSuccess shouldBe true
    }
    withClue(s"we now accept '$re' -- move it out of the exclusion list: ") {
      Try(Pattern.compile(re)).isSuccess shouldBe false
      ()
    }
  }

  "the predefined classes" should "match java at the top level" in {
    agreesWithJava("\\d+")
    agreesWithJava("\\D+")
    agreesWithJava("\\s+")
    agreesWithJava("\\S+")
    agreesWithJava("\\w+")
    agreesWithJava("\\W+")
    agreesWithJava("\\h+")
    agreesWithJava("\\H+")
    agreesWithJava("\\v+")
    agreesWithJava("\\V+")
    agreesWithJava("a\\hb")
    agreesWithJava("a\\vb")
  }

  they should "match java inside a class, alone and in the union/intersection algebra" in {
    agreesWithJava("[\\d]+")
    agreesWithJava("[\\D]+")
    agreesWithJava("[\\w]+")
    agreesWithJava("[\\W]+")
    agreesWithJava("[\\s]+")
    agreesWithJava("[\\S]+")
    agreesWithJava("[\\h]+")
    agreesWithJava("[\\H]+")
    agreesWithJava("[\\v]+")
    agreesWithJava("[\\V]+")
    agreesWithJava("[\\d\\w]+")
    agreesWithJava("[\\d-]+")
    agreesWithJava("[\\d-\\w]+")
    agreesWithJava("[^\\d]+")
    agreesWithJava("[^\\w]+")
    agreesWithJava("[a-z&&\\w]+")
    agreesWithJava("[a-z&&\\h]+")
    agreesWithJava("[^\\h]+")
    agreesWithJava("[\\d\\s]+")
    agreesWithJava("[\\p{Alpha}\\d]+")
    agreesWithJava("[\\p{Alpha}&&[^\\p{Lower}]]+")
  }

  they should "give the same set at the top level and in a class" in {
    // an internal invariant: `\x` and `[\x]` must agree with each other as well as with java
    for (e <- List("d", "D", "s", "S", "w", "W", "h", "H", "v", "V")) {
      agreesWithJava(s"\\$e")
      agreesWithJava(s"[\\$e]")
    }
  }

  "\\R" should "match java's linebreak sequences" in {
    agreesWithJava("\\R")
    agreesWithJava("a\\Rb")
    agreesWithJava("\\R\\R")
    agreesWithJava("a\\R\\Rb")
    agreesWithJava("[\\s\\r\\n]+")
  }

  "\\p{...} and \\P{...}" should "cover every POSIX block java defines as US-ASCII" in {
    val names = List("Lower", "Upper", "ASCII", "Alpha", "Digit", "Alnum", "Punct", "Graph",
      "Print", "Blank", "Cntrl", "XDigit", "Space")
    for (name <- names) {
      agreesWithJava(s"\\p{$name}")
      agreesWithJava(s"\\p{$name}+")
      agreesWithJava(s"\\P{$name}")
      agreesWithJava(s"\\P{$name}+")
      agreesWithJava(s"[\\p{$name}]+")
      agreesWithJava(s"[^\\p{$name}]+")
    }
    agreesWithJava("\\p{Alpha}+")
    agreesWithJava("\\p{Digit}+")
    agreesWithJava("\\p{Punct}")
    agreesWithJava("\\p{Blank}")
    agreesWithJava("\\p{XDigit}+")
    agreesWithJava("\\P{Alpha}+")
  }

  they should "reject the names java rejects" in {
    // java's POSIX names are case-sensitive and need their braces
    rejectedByBoth("\\p{lower}")
    rejectedByBoth("\\p{ALPHA}")
    rejectedByBoth("\\p{Alph}")
    rejectedByBoth("\\p")
    rejectedByBoth("\\p{}")
    rejectedByBoth("\\p{Alpha")
  }

  they should "leave java's non-POSIX properties unsupported, on purpose" in {
    // these are the documented gaps: they need the Unicode tables, not the ASCII blocks
    unsupportedByUs("\\p{L}")
    unsupportedByUs("\\p{Lu}")
    unsupportedByUs("\\p{IsGreek}")
    unsupportedByUs("\\p{IsAlphabetic}")
    unsupportedByUs("\\p{InGreek}")
    unsupportedByUs("\\p{javaLowerCase}")
    unsupportedByUs("\\p{javaWhitespace}")
    unsupportedByUs("\\p{Sc}")
  }

  "\\cX" should "match java for every character java accepts there" in {
    // java takes any character here and maps it with `x ^ 0x40` (`\ca` is '!', `\c0` is 'p'),
    // so the table is generated rather than listed.
    for (c <- 0x20 to 0x7e) {
      val re = s"\\c${c.toChar}"
      agreesWithJava(re, List("", "A", "a", "0", (c ^ 0x40).toChar.toString))
      agreesWithJava(s"[$re]", List("", "A", "a", (c ^ 0x40).toChar.toString))
    }
    agreesWithJava("\\cA")
    agreesWithJava("[\\cA]+")
    rejectedByBoth("\\c")
  }

  "\\Q...\\E" should "quote its body literally" in {
    agreesWithJava("\\Qa.b\\E")
    agreesWithJava("\\Q[a-z]\\E")
    agreesWithJava("a\\Q*\\E")
    agreesWithJava("\\Q\\E")
    agreesWithJava("\\Qab")
    agreesWithJava("\\Qa\\E+")
    agreesWithJava("(\\Qa.b\\E)")
    agreesWithJava("\\Qa\\E|\\Qb\\E")
    agreesWithJava("[\\Q]\\E]")
    agreesWithJava("[\\Q]\\E]+")
    agreesWithJava("[\\Qa-z\\E]")
    agreesWithJava("[\\Qa\\E-z]+")
    agreesWithJava("[\\Qab\\E-c]+")
    agreesWithJava("[\\Q\\E\\d]+")
    agreesWithJava("[\\Qa-z\\E&&\\w]+")
  }

  they should "reject a quantifier dangling off an empty quote, as java does" in {
    rejectedByBoth("\\Q\\E*")
    rejectedByBoth("\\Q\\E+")
  }

  they should "run an unterminated quote to the end of the input" in {
    agreesWithJava("\\Qa.b", List("a.b", "axb", ""))
    agreesWithJava("\\Q[a-z]", List("[a-z]", "a", ""))
  }

  "a set escape" should "not be usable where java demands a single character" in {
    // `\R` is a sequence, not a set, so java rejects it inside a class, and we have no
    // representation for it there either
    rejectedByBoth("[\\R]")
    rejectedByBoth("\\E")
    rejectedByBoth("a\\Eb")
  }
}
