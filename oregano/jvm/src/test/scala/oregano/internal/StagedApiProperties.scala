/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatestplus.scalacheck.ScalaCheckPropertyChecks
import org.scalacheck.Gen
import oregano.{Regex, regex}

/** The staged API against java on *random* inputs, not a fixed table.
  *
  * `StagedApiTests` uses sixteen hand-picked strings; three defects came out of it, all in
  * macro-generated code, which suggests the edges are denser than sixteen strings can see.
  * This samples short strings from a small alphabet -- enough to hit every combination of
  * the characters that matter at lengths up to six -- and compares all four searching
  * entry points to `java.util.regex`.
  */
class StagedApiProperties extends AnyFlatSpec with ScalaCheckPropertyChecks {

  private val patterns = List("[a-c]*", "b", "(a|b)+", "a(b)?", "(a)|(b)", "(?:ab)*")

  /** the macro needs a literal at each call site, so the pattern set is enumerated */
  private def staged(re: String): Regex[?] = re match {
    case "[a-c]*"  => "[a-c]*".regex
    case "b"       => "b".regex
    case "(a|b)+"  => "(a|b)+".regex
    case "a(b)?"   => "a(b)?".regex
    case "(a)|(b)" => "(a)|(b)".regex
    case "(?:ab)*" => "(?:ab)*".regex
    case other     => throw new IllegalArgumentException(other)
  }

  private val inputs: Gen[String] =
    for {
      len <- Gen.choose(0, 6)
      cs  <- Gen.listOfN(len, Gen.oneOf('a', 'b', 'c', '-'))
    } yield cs.mkString

  private def javaGroups(re: String, in: String): Option[List[String]] = {
    val m = java.util.regex.Pattern.compile(re).matcher(in)
    if (!m.matches()) None
    else
      Some((1 to m.groupCount).toList.map { i =>
        if (m.start(i) < 0) null.asInstanceOf[String] else in.substring(m.start(i), m.end(i))
      })
  }

  it should "agree with java on split and unapplySeq for random inputs" in {
    val jp = patterns.map(p => p -> java.util.regex.Pattern.compile(p)).toMap
    patterns.foreach { re =>
      val r = staged(re)
      forAll(inputs) { in =>
        withClue(s"$re / split '$in': ") {
          assert(r.split(in).toList == jp(re).split(in).toList,
            s"got ${r.split(in).toList}, java ${jp(re).split(in).toList}")
        }
        withClue(s"$re / unapplySeq '$in': ") {
          assert(r.unapplySeq(in) == javaGroups(re, in),
            s"got ${r.unapplySeq(in)}, java ${javaGroups(re, in)}")
        }
      }
    }
  }

  it should "agree with java on findFirstIn and findPrefixOf for random inputs" in {
    patterns.foreach { re =>
      val r  = staged(re)
      val jp = java.util.regex.Pattern.compile(re)
      forAll(inputs) { in =>
        withClue(s"$re / find '$in': ") {
          val m = jp.matcher(in)
          val expected = if (m.find()) Some(in.substring(m.start, m.end)) else None
          assert(r.findFirstIn(in) == expected, s"got ${r.findFirstIn(in)}, java $expected")
        }
        withClue(s"$re / prefix '$in': ") {
          val m = jp.matcher(in)
          val expected = if (m.lookingAt()) Some(in.substring(m.start, m.end)) else None
          assert(r.findPrefixOf(in) == expected, s"got ${r.findPrefixOf(in)}, java $expected")
        }
      }
    }
  }
}
