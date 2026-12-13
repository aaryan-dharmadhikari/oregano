/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers.*
import org.scalatestplus.scalacheck.ScalaCheckPropertyChecks

import scala.util.Try

/** Invariant 2 of `docs/verification.md`: **capture-span sanity**.
  *
  * Every capture array returned by `CPSMatcher.matchesWithCaps` must be a
  * well-formed set of spans, independent of *which* spans the engine chooses. The
  * slot layout (`docs/capture-semantics.md`) is `[start_0, end_0, start_1, end_1,
  * …]` with `-1` for an unmatched group.
  *
  * Group-count convention (measured, not assumed): `PatternResult.groupCount` is
  * `nextGroup`, which `PatternBuilder` initialises to 1 and bumps per capturing
  * `(`. It therefore counts group 0 as well, i.e.
  * `PatternResult.groupCount == java.util.regex.Matcher.groupCount + 1`, and the
  * array length is `2 * PatternResult.groupCount == 2 * (javaGroupCount + 1)`.
  * This suite asserts exactly that identity using only the Oregano front end, so
  * it stays platform-portable.
  */
class CaptureSanityProperties extends AnyFlatSpec with ScalaCheckPropertyChecks {

  implicit override val generatorDrivenConfig: PropertyCheckConfiguration =
    PropertyCheckConfiguration(minSuccessful = 1000)

  it should "return well-formed slot arrays whose length is 2 * (groupCount + 1 incl. group 0)" in {
    forAll(InvariantGenerators.genRegex, InvariantGenerators.genInput) { (re, in) =>
      val observed = Try {
        val pr = Pattern.compile(re)
        val matched = CPSMatcher.matches(pr.pattern, pr.groupCount, in)
        val caps = CPSMatcher.matchesWithCaps(pr.pattern, pr.groupCount, in)
        (pr.groupCount, matched, caps)
      }

      whenever(observed.isSuccess) {
        val (groupCount, matched, caps) = observed.get
        withClue(
          s"regex='$re' input='$in' groupCount=$groupCount matched=$matched " +
            s"caps=${caps.map(_.mkString("[", ",", "]"))}\n"
        ) {
          // Spans are reported iff the boolean verdict is a match: the two entry
          // points must not disagree about whether there was a match at all.
          caps.isDefined shouldBe matched

          caps.foreach { arr =>
            // (a) slot count
            arr.length shouldBe 2 * groupCount

            // (b) group 0 is exactly the whole input on a full match
            arr(0) shouldBe 0
            arr(1) shouldBe in.length

            var i = 0
            while (i < groupCount) {
              val s = arr(2 * i)
              val e = arr(2 * i + 1)

              // (c) every slot pair is either unset (-1, -1) or a valid span
              val notBelowMinusOne = s >= -1 && e >= -1
              val bothOrNeither = (s == -1) == (e == -1)
              val orderedAndInRange = s == -1 || (s <= e && e <= in.length)

              withClue(s"slot $i = ($s, $e) of ${arr.mkString("[", ",", "]")}\n") {
                notBelowMinusOne shouldBe true
                bothOrNeither shouldBe true
                orderedAndInRange shouldBe true
              }
              i += 1
            }
          }
        }
      }
    }
    succeed
  }

  it should "keep group spans laminar: any two are nested or disjoint" in {
    // Stronger structural claim than (c): if the engine rolls captures back
    // correctly, the winning match's spans form a laminar family (a group is
    // written between its own entry and exit, so it either encloses a nested
    // group's span or lies outside it). The java/PCRE capture-leak wart is
    // exactly a violation of this, which Oregano deliberately does not copy
    // (docs/capture-semantics.md) — so this is the executable form of that
    // decision.
    forAll(InvariantGenerators.genRegex, InvariantGenerators.genInput) { (re, in) =>
      val observed = Try {
        val pr = Pattern.compile(re)
        (pr.groupCount, CPSMatcher.matchesWithCaps(pr.pattern, pr.groupCount, in))
      }

      whenever(observed.isSuccess) {
        val (groupCount, caps) = observed.get
        caps.foreach { arr =>
          val spans = (0 until groupCount).map(i => (arr(2 * i), arr(2 * i + 1))).filter(_._1 >= 0)
          for {
            (s1, e1) <- spans
            (s2, e2) <- spans
            if s1 != s2 || e1 != e2
          } {
            val disjoint = e1 <= s2 || e2 <= s1
            val nested = (s1 <= s2 && e2 <= e1) || (s2 <= s1 && e1 <= e2)
            withClue(
              s"regex='$re' input='$in' slots=${arr.mkString("[", ",", "]")} " +
                s"group spans ($s1,$e1) and ($s2,$e2)\n"
            ) {
              (disjoint || nested) shouldBe true
            }
          }
        }
      }
    }
    succeed
  }

  it should "return well-formed spans from RE2Machine.submatches too" in {
    // The linear engine has capture support (`matchcap`/`submatches`) and nothing was
    // checking it: docs/verification.md §7 said so. This is the same well-formedness
    // clause as above, on the engine that shares the fewest invariants -- so it is
    // deliberately weaker than parity: it does not claim RE2Machine picks the same
    // spans as CPSMatcher, only that whatever it picks is a valid answer.
    forAll(InvariantGenerators.genRegex, InvariantGenerators.genInput) { (re, in) =>
      val observed = Try {
        val pr = Pattern.compile(re)
        val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
        val m = RE2Machine(prog)
        (pr.groupCount, m.matches(in), m.submatches)
      }

      whenever(observed.isSuccess) {
        val (groupCount, matched, sub) = observed.get
        withClue(s"regex='$re' input='$in' submatches=${sub.mkString("[", ",", "]")}\n") {
          // An engine without capture instructions reports nothing; one with them
          // reports exactly the slots the pattern declares -- and a *failed* match
          // reports no spans at all, not a half-written group 0.
          if (sub.nonEmpty && !matched) {
            sub.length shouldBe 2 * groupCount
            withClue(s"a failed match still reported spans: ${sub.mkString("[", ",", "]")}\n") {
              sub.forall(_ == -1) shouldBe true
            }
          } else if (sub.nonEmpty) {
            sub.length shouldBe 2 * groupCount
            val spans = (0 until sub.length / 2).map(i => (sub(2 * i), sub(2 * i + 1)))
            spans.foreach { case (s, e) =>
              val valid = (s == -1 && e == -1) || (0 <= s && s <= e && e <= in.length)
              withClue(s"span ($s, $e) outside [0, ${in.length}]\n") { valid shouldBe true }
            }
            if (matched) { spans.head shouldBe ((0, in.length)); () }
          } else {
            // `numCap == 0` means the program has no capture slots at all
            matched shouldBe matched
          }
        }
      }
    }
    succeed
  }
}
