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

/** The unanchored Pike VM `find` is the most recently changed code in the branch and the
  * least covered: `RuntimeEngineTests` compares it to java on seven patterns × fourteen
  * hand-picked inputs.
  *
  * The risk is not "does it find something" -- it is *which* match it reports. A Pike VM
  * that seeds start threads in the wrong order reports a match that java would not, and
  * java's rule for `find` is leftmost-first, not leftmost-longest. Alternations where the
  * two differ (`(ab|a)+c`) are exactly the shapes that expose it.
  */
class RuntimeEngineFindProperties extends AnyFlatSpec with ScalaCheckPropertyChecks {

  private val patterns = List(
    "(?:a+)+b",
    "(a*)*b",
    "(a|b)*c",
    "(ab|a)+c",
    "a*b",
    "[ab]{2,3}c",
    "(a?)+b"
  )

  private def staged(re: String): Regex[?] = re match {
    case "(?:a+)+b" => "(?:a+)+b".regex
    case "(a*)*b"   => "(a*)*b".regex
    case "(a|b)*c"  => "(a|b)*c".regex
    case "(ab|a)+c" => "(ab|a)+c".regex
    case "a*b"      => "a*b".regex
    case "[ab]{2,3}c" => "[ab]{2,3}c".regex
    case _          => "(a?)+b".regex
  }

  private val inputs: Gen[String] =
    for {
      len <- Gen.choose(0, 7)
      cs  <- Gen.listOfN(len, Gen.oneOf('a', 'b', 'c', 'z'))
    } yield cs.mkString

  it should "report the same leftmost match as java, from the runtime engine and from the staged path" in {
    patterns.foreach { re =>
      val jp  = java.util.regex.Pattern.compile(re)
      val rt  = oregano.Regex.runtimeEngine(re)
      val st  = staged(re)
      forAll(inputs) { in =>
        def jvmFind: Option[String] = {
          val m = jp.matcher(in)
          if (m.find()) Some(in.substring(m.start, m.end)) else None
        }
        withClue(s"$re / find '$in': runtime=$rt staged=$st java=${jvmFind}: ") {
          assert(rt.findFirstIn(in) == jvmFind)
          assert(st.findFirstIn(in) == jvmFind)
        }
        withClue(s"$re / prefix '$in': ") {
          val m = jp.matcher(in)
          val expected = if (m.lookingAt()) Some(in.substring(m.start, m.end)) else None
          assert(rt.findPrefixOf(in) == expected)
          assert(st.findPrefixOf(in) == expected)
        }
      }
    }
  }

  it should "split into the same pieces as java" in {
    patterns.foreach { re =>
      val jp = java.util.regex.Pattern.compile(re)
      val rt = oregano.Regex.runtimeEngine(re)
      val st = staged(re)
      forAll(inputs) { in =>
        withClue(s"$re / split '$in': ") {
          assert(rt.split(in).toList == jp.split(in).toList)
          assert(st.split(in).toList == jp.split(in).toList)
        }
      }
    }
  }
}
