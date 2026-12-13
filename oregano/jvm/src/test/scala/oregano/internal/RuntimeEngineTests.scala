/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import oregano.Regex

/** `Regex.runtimeEngine` is a new public-ish path: the staged matcher emits calls into it
  * whenever a program is not linearly searchable, so every non-trivial `X.regex` in user
  * code can end up here. It is Oregano's own engines (not `scala.util.matching`), so its
  * four searching entry points have to be checked against java one by one -- `matches` was
  * already covered by the invariant suites through `BacktrackVM`, `find*`/`split` were not.
  */
class RuntimeEngineTests extends AnyFlatSpec {

  private def j(re: String) = java.util.regex.Pattern.compile(re)

  private val patterns = List(
    "(?:a+)+b", "(a*)*b", "(a|aa)*c", "(a|b)*c", "a*b", "(ab)+c", "(\\w+)@(\\w+)\\.com"
  )

  private val inputs = List(
    "", "a", "b", "ab", "aab", "abc", "aaab", "abab", "ac", "acac", "a@b.com",
    "name@host.com", "x name@host.com y", "aa b aa"
  )

  it should "agree with java on findPrefixOf" in {
    patterns.foreach { re =>
      val rt = Regex.runtimeEngine(re)
      inputs.foreach { in =>
        val expected = Option(j(re).matcher(in).find()).filter(identity).flatMap { _ =>
          val m = j(re).matcher(in)
          if (m.lookingAt()) Some(in.substring(m.start, m.end)) else None
        }
        withClue(s"$re / '$in': ") {
          assert(rt.findPrefixOf(in) == expected,
            s"findPrefixOf gave ${rt.findPrefixOf(in)}, java lookingAt gives $expected")
        }
      }
    }
  }

  it should "agree with java on findFirstIn" in {
    patterns.foreach { re =>
      val rt = Regex.runtimeEngine(re)
      inputs.foreach { in =>
        val m = j(re).matcher(in)
        val expected = if (m.find()) Some(in.substring(m.start, m.end)) else None
        withClue(s"$re / '$in': ") {
          assert(rt.findFirstIn(in) == expected,
            s"findFirstIn gave ${rt.findFirstIn(in)}, java find gives $expected")
        }
      }
    }
  }

  it should "agree with java on split" in {
    patterns.foreach { re =>
      val rt = Regex.runtimeEngine(re)
      inputs.foreach { in =>
        val expected = j(re).split(in).toList
        withClue(s"$re / '$in': ") {
          assert(rt.split(in).toList == expected,
            s"split gave ${rt.split(in).toList}, java gives $expected")
        }
      }
    }
  }

  it should "report java's capture text, with null for an unset group" in {
    patterns.foreach { re =>
      val rt = Regex.runtimeEngine(re)
      inputs.foreach { in =>
        val m = j(re).matcher(in)
        // groups only: a Scala extractor does not bind group 0
        val expected: Option[List[String]] =
          if (m.matches()) Some((1 to m.groupCount).toList.map(i =>
            if (m.start(i) < 0) null.asInstanceOf[String] else in.substring(m.start(i), m.end(i))))
          else None
        val got = rt.unapplySeq(in)
        withClue(s"$re / '$in': ") {
          assert(got == expected, s"unapplySeq gave $got, java gives $expected")
        }
      }
    }
  }

  it should "find an empty match at the end of input past a budget-exhausting prefix" in {
    // CI's witness had a `\\Z` alternative; `$` is the same shape without the unicode escape, and
    // it exercises the same path: the first branch exhausts the step budget at position 0, the
    // second matches empty only at position 4. `BacktrackVM.find` used to `return` the first
    // position's verdict, so the scan never reached the end and reported no match at all.
    val re = "((?:[bc]*)+)+zz|$"
    val in = "cccb"
    val pr = Pattern.compile(re)
    assert(BacktrackVM.find(ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount), in),
        s"BacktrackVM.find missed the empty match at the end of '$in'")
    assert(CPSMatcher.find(pr.pattern, pr.groupCount, in),
        s"CPSMatcher.find missed the empty match at the end of '$in'")
    assert(Regex.runtimeEngine(re).findFirstIn(in) == Some(""),
        s"runtime find gave ${Regex.runtimeEngine(re).findFirstIn(in)}")
  }
}
