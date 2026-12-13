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
import scala.util.Try

/** `split`, against java, including the parts java's documentation has to spell out.
  *
  * `split` was wrong three times during integration: trailing empties, the empty input, and the
  * limit argument. Each was fixed against a single example. This compares every string of length
  * 0-4 over `{a,b}` for a corpus of separators, so the rules are pinned by the whole domain rather
  * than by the examples that happened to be tried.
  *
  * `Regex.runtime` is backed by `scala.util.matching.Regex`, i.e. the JDK, so it is not an Oregano
  * matcher at all. The runtime-path tests here use `Regex.runtimeEngine`, which is the engine
  * used when staging is unavailable. The empty pattern is skipped there because Oregano's parser
  * rejects it; `Regex.runtime` can still delegate it to the JDK.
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
    val (supported, unsupported) = corpus.partition(re => Try(Pattern.compile(re)).isSuccess)
    if (unsupported.nonEmpty) info(s"Oregano's runtime parser rejects: $unsupported")
    supported.foreach { re =>
      inputs.foreach { in =>
        withClue(s"split(/$re/) on '$in': ") {
          Regex.runtimeEngine(re).split(in).toList shouldBe javaSplit(re, in, 0)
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

  it should "agree with java on lazy separators" in {
    val lazyCorpus = List(
      "a*?", "a+?", "a??", "a{0,3}?", "a{2,3}?", "a{2,}?", "a{2,}?b",
      "(a|b)*?", "(a|b)+?", "(a|b)??", "(?:ab|a)*?", "a*?b", "a+?b", "(a*)*?", "(a*?)*"
    )
    var n = 0
    lazyCorpus.foreach { re =>
      inputs.foreach { in =>
        withClue(s"split(/$re/) on '$in': ") {
          Regex.runtimeEngine(re).split(in).toList shouldBe javaSplit(re, in, 0)
        }
        n += 1
      }
    }
    info(s"$n lazy-separator splits agreed with java")
    assert(n > 400, s"only $n comparisons ran")
  }

  it should "agree with java on the staged path for lazy separators" in {
    val lazyStaged =
      List(
        ("a*?", (in: String) => "a*?".regex.split(in).toList),
        ("a+?", (in: String) => "a+?".regex.split(in).toList),
        ("a??", (in: String) => "a??".regex.split(in).toList),
        ("a{0,3}?", (in: String) => "a{0,3}?".regex.split(in).toList),
        ("(?:ab|a)*?", (in: String) => "(?:ab|a)*?".regex.split(in).toList),
        ("a{2,3}?b", (in: String) => "a{2,3}?b".regex.split(in).toList)
      )
    var n = 0
    lazyStaged.foreach { case (re, split) =>
      inputs.foreach { in =>
        withClue(s"staged split(/$re/) on '$in': ") {
          split(in) shouldBe javaSplit(re, in, 0)
        }
        n += 1
      }
    }
    info(s"$n staged lazy-separator splits agreed with java")
    assert(n > 150, s"only $n comparisons ran")
  }

  it should "agree with java on dot separators and line terminators" in {
    val dotCorpus = List(".", ".*?", ".+", "a.", "a.*?", "[^\\n]", "[\\s\\S]")
    val terminators = List('\n', '\r', 0x85.toChar, 0x2028.toChar, 0x2029.toChar)
    val dotInputs = List("", "a", "ab", "a\nb") ++
        terminators.flatMap(c => List(c.toString, s"a${c}b"))
    var n = 0
    dotCorpus.foreach { re =>
      dotInputs.foreach { in =>
        withClue(s"split(/$re/) on '$in': ") {
          Regex.runtimeEngine(re).split(in).toList shouldBe javaSplit(re, in, 0)
        }
        n += 1
      }
    }
    info(s"$n dot/line-terminator splits agreed with java")
    assert(n >= 90, s"only $n comparisons ran")
    for (in <- dotInputs) {
      withClue(s"staged split(/./) on '$in': ") {
        ".".regex.split(in).toList shouldBe javaSplit(".", in, 0)
      }
    }
  }

  it should "keep the documented edge cases" in {
    "a*".regex.split("").toList shouldBe List("")
    "a*".regex.split("aaa").toList shouldBe List() // every split is empty: java drops them all
    "b".regex.split("abc").toList shouldBe List("a", "c")
    "b".regex.split("").toList shouldBe List("")
  }
}
