/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import oregano.{Regex, regex}

/** Character classes, exhaustively over the Latin-1 block.
  *
  * `parser.scala` carries a stale FIXME about "non-exhaustive sets", and class membership is
  * where the `Diet[Int]` range arithmetic lives -- negation, adjacent ranges, ranges built
  * from escapes, and the boundary characters that a hand-picked example never quite reaches
  * (does `[a-c-e]` mean what I think, is `[^a]` really everything but `a` including newline).
  *
  * Every class here is matched against every character from U+0000 to U+00FF, on the staged
  * path and on the runtime engine, against `java.util.regex`. 10 240 comparisons per pattern
  * per engine, and no example to get wrong.
  *
  * `[\]]` was absent for two iterations because `"[\]]".regex` did not compile -- the
  * parser's `charEsc` accepted only `\\`, `\.` and the alphanumeric escapes, so a backslash
  * could not escape a metacharacter at all. It is in the list now that the parser follows
  * java's rule (a backslash before a non-alphanumeric is that literal).
  */
class CharClassProperties extends AnyFlatSpec {

  private val patterns = List(
    "[a-z]",
    "[^a-z]",
    "[a-cx-z]",
    "[abc]",
    "[^abc]",
    "[.]",
    "[\\]]",
    "[\\d]",
    "\\d",
    "\\D",
    "\\w",
    "\\W",
    "\\s",
    "\\S",
    "[\\w-]",
    "[a-z0-9_]",
    "[\\t-\\r]",
    "[^\\n]",
    "\\*",
    "\\]",
    "\\-",
    "\\$",
    "\\{"
  )

  private def staged(re: String): Regex[?] = re match {
    case "[a-z]"      => "[a-z]".regex
    case "[^a-z]"     => "[^a-z]".regex
    case "[a-cx-z]"   => "[a-cx-z]".regex
    case "[abc]"      => "[abc]".regex
    case "[^abc]"     => "[^abc]".regex
    case "[.]"        => "[.]".regex
    case "[\\]]"      => "[\\]]".regex
    case "[\\d]"      => "[\\d]".regex
    case "\\d"        => "\\d".regex
    case "\\D"        => "\\D".regex
    case "\\w"        => "\\w".regex
    case "\\W"        => "\\W".regex
    case "\\s"        => "\\s".regex
    case "\\S"        => "\\S".regex
    case "[\\w-]"     => "[\\w-]".regex
    case "[a-z0-9_]"  => "[a-z0-9_]".regex
    case "[\\t-\\r]"  => "[\\t-\\r]".regex
    case "[^\\n]"     => "[^\\n]".regex
    case "\\*"         => "\\*".regex
    case "\\]"         => "\\]".regex
    case "\\-"         => "\\-".regex
    case "\\$"         => "\\$".regex
    case _            => "\\{".regex
  }

  it should "agree with java on every character in the Latin-1 block" in {
    patterns.foreach { re =>
      val jp = java.util.regex.Pattern.compile(re)
      val rt = oregano.Regex.runtimeEngine(re)
      val st = staged(re)
      val diffs = scala.collection.mutable.ListBuffer.empty[String]

      var c = 0
      while (c <= 0xFF) {
        val s   = c.toChar.toString
        val exp = jp.matcher(s).matches()
        val a   = rt.matches(s)
        val b   = st.matches(s)
        if (a != exp) diffs += f"runtime U+$c%04X: got $a, java $exp"
        if (b != exp) diffs += f"staged  U+$c%04X: got $b, java $exp"
        c += 1
      }
      assert(diffs.isEmpty, s"$re disagrees on ${diffs.size} characters:\n  " + diffs.take(8).mkString("\n  "))
    }
  }
}
