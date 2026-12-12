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

/** `split`, against java, including the parts java's documentation has to spell out.
  *
  * `split` was wrong three times during integration: trailing empties, the empty input, and the
  * limit argument. Each was fixed against a single example. This compares every string of length
  * 0-4 over `{a,b}` for a corpus of separators, so the rules are pinned by the whole domain rather
  * than by the examples that happened to be tried.
  *
  * The rules being checked, from `java.util.regex.Pattern#split`:
  *
  *  - a zero-width match at the start never produces a leading empty string;
  *  - with limit 0, trailing empty strings are removed, but a single empty string stays `[""]`;
  * There is no `split(CharSequence, Int)` in this API, so only java's default limit (0) is
  * observable here; the trailing-empty rule is the one that differs between limits, and it is
  * pinned directly in the last test.
  */
class SplitDifferential extends AnyFlatSpec with Matchers {

  private val corpus =
    List("a", "b", "ab", "[ab]", "(a)", "(a|b)", "(?:a)+", "a*", "b+a", "\\b", "^", "$", "a+", "")

  private def inputs: List[String] = {
    val alphabet = List("a", "b")
    def ofLen(n: Int): List[String] =
      if (n == 0) List("")
      else for (c <- alphabet; rest <- ofLen(n - 1)) yield c + rest
    (0 to 4).toList.flatMap(ofLen)
  }

  private def javaSplit(re: String, in: String, limit: Int): List[String] =
    java.util.regex.Pattern.compile(re).split(in, limit).toList

  it should "agree with java on every input, with the default limit" in {
    var n = 0
    corpus.foreach { re =>
      inputs.foreach { in =>
        withClue(s"split(/$re/) on '$in': ") {
          Regex.runtime(re).split(in).toList shouldBe javaSplit(re, in, 0)
        }
        n += 1
      }
    }
    info(s"$n default-limit splits agreed with java")
    assert(n > 400, s"only $n comparisons ran")
  }

  it should "agree with java on the staged path, for patterns it can stage" in {
    var n = 0
    def check(re: String, staged: String => List[String]): Unit =
      inputs.foreach { in =>
        withClue(s"staged split(/$re/) on '$in': ") {
          staged(in) shouldBe javaSplit(re, in, 0)
        }
        n += 1
      }
    check("a", (in: String) => "a".regex.split(in).toList)
    check("(a)", (in: String) => "(a)".regex.split(in).toList)
    check("[ab]", (in: String) => "[ab]".regex.split(in).toList)
    check("(?:a)+", (in: String) => "(?:a)+".regex.split(in).toList)
    check("a*", (in: String) => "a*".regex.split(in).toList)
    check("b+a", (in: String) => "b+a".regex.split(in).toList)
    info(s"$n staged splits agreed with java")
  }

  it should "keep the documented edge cases" in {
    "a*".regex.split("").toList shouldBe List("")
    "a*".regex.split("aaa").toList shouldBe List() // every split is empty: java drops them all
    "b".regex.split("abc").toList shouldBe List("a", "c")
    "b".regex.split("").toList shouldBe List("")
  }
}
