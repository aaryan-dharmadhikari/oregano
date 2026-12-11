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

/** Invariant 3 of `docs/verification.md`: **determinism**.
  *
  * Matching is a pure function of (pattern, input): the same input matched twice,
  * on freshly compiled artefacts or on a reused engine instance, must give the
  * identical verdict and the identical capture slots. That matters beyond
  * tidiness because two of the engines carry mutable state —
  * `BacktrackVM` allocates per call but `RE2Machine` owns reusable thread queues,
  * a thread pool and a `matchcap` buffer, so a missed reset would show up here as
  * a second-call divergence long before it showed up as a wrong answer in the wild.
  *
  * Portable (no `java.util.regex`), so it also runs on Scala.js and Native.
  */
class DeterminismProperties extends AnyFlatSpec with ScalaCheckPropertyChecks {

  implicit override val generatorDrivenConfig: PropertyCheckConfiguration =
    PropertyCheckConfiguration(minSuccessful = 200)

  private def slots(o: Option[Array[Int]]): Option[List[Int]] = o.map(_.toList)

  private final case class Observation(
      vm: Boolean,
      caps: Option[List[Int]],
      cps: Boolean,
      re2: Boolean
  )

  private def observe(re: String, in: String): Try[Observation] = Try {
    val pr = Pattern.compile(re)
    val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
    Observation(
      vm = BacktrackVM.matches(prog, in),
      caps = slots(CPSMatcher.matchesWithCaps(pr.pattern, pr.groupCount, in)),
      cps = CPSMatcher.matches(pr.pattern, pr.groupCount, in),
      re2 = RE2Machine(prog).matches(in)
    )
  }

  it should "give the identical verdict and slots on a second, freshly compiled run" in {
    forAll(InvariantGenerators.genRegex, InvariantGenerators.genInput) { (re, in) =>
      val first = observe(re, in)
      val second = observe(re, in)
      whenever(first.isSuccess && second.isSuccess) {
        withClue(s"regex='$re' input='$in'\nfirst =$first\nsecond=$second\n") {
          second.get shouldBe first.get
        }
      }
    }
    succeed
  }

  it should "give the identical result when the same compiled artefacts are reused" in {
    // Same Prog, same Pattern, same machine: call twice rather than recompiling.
    // This is the state-leak check — any leftover queue/pool/matchcap state in
    // RE2Machine, or any capture array not reset in CPSMatcher, shows up here.
    forAll(InvariantGenerators.genRegex, InvariantGenerators.genInput) { (re, in) =>
      val observed = Try {
        val pr = Pattern.compile(re)
        val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
        val machine = RE2Machine(prog)

        def once(): (Boolean, Option[List[Int]], Boolean, Boolean) =
          (
            BacktrackVM.matches(prog, in),
            slots(CPSMatcher.matchesWithCaps(pr.pattern, pr.groupCount, in)),
            CPSMatcher.matches(pr.pattern, pr.groupCount, in),
            machine.matches(in)
          )

        (once(), once(), once())
      }

      whenever(observed.isSuccess) {
        val (a, b, c) = observed.get
        withClue(s"regex='$re' input='$in'\ncall1=$a\ncall2=$b\ncall3=$c\n") {
          b shouldBe a
          c shouldBe a
        }
      }
    }
    succeed
  }

  it should "give the same verdicts when one RE2Machine instance is reused across inputs as when each input gets a fresh one" in {
    // Stronger form of the state-leak check: interleave different inputs on one
    // machine (so any state that survives a call is fed a *different* input next)
    // and compare against a freshly built machine per input. Enumerates the whole
    // short-input space rather than sampling it, because ordering effects are
    // exactly what a random sampler is worst at finding.
    val inputs = InvariantGenerators.allStrings("abc", 4)
    forAll(InvariantGenerators.genRegex) { re =>
      val compiled = InvariantGenerators.compileProg(re)
      whenever(compiled.isDefined) {
        val (_, prog) = compiled.get
        val reused = RE2Machine(prog)
        for (in <- inputs) {
          val got = reused.matches(in)
          val fresh = RE2Machine(prog).matches(in)
          withClue(s"regex='$re' input='$in' reused=$got fresh=$fresh\n") {
            got shouldBe fresh
          }
        }
        // and a second sweep in the same order must reproduce the first exactly
        for (in <- inputs) {
          withClue(s"regex='$re' input='$in' second sweep\n") {
            reused.matches(in) shouldBe RE2Machine(prog).matches(in)
          }
        }
      }
    }
    succeed
  }
}
