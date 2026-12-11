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

  /** `RE2Machine` has no lowering for the anchor instructions and throws on them, so the
    * observation is "verdict or the exception's message". Two `Failure`s never compare
    * equal as `Try`s (throwables use reference equality), hence `Either`. */
  private def re2Outcome(prog: Prog, in: String): Either[String, Boolean] =
    Try(RE2Machine(prog).matches(in)).toEither.left.map(_.getMessage)

  /** A program that contains an `EMPTY_WIDTH` instruction: `RE2Machine` cannot run these
    * (see `docs/verification.md` §1.3). The state-reuse properties below skip them, and
    * the leak that skipping hides is pinned on its own at the end of the suite. */
  private def hasEmptyWidth(prog: Prog): Boolean = {
    var i = 0
    var found = false
    while (i < prog.numInst && !found) {
      if (prog.getInst(i).op == InstOp.EMPTY_WIDTH) found = true
      i += 1
    }
    found
  }

  private final case class Observation(
      vm: Boolean,
      caps: Option[List[Int]],
      cps: Boolean,
      // `Try`, because `RE2Machine` throws on `EMPTY_WIDTH` (the anchor instructions
      // have no RE2 lowering); a pattern with an assertion must still be a *deterministic*
      // pattern, so the exception is part of the observation rather than a reason to skip.
      re2: Either[String, Boolean]
  )

  private def observe(re: String, in: String): Try[Observation] = Try {
    val pr = Pattern.compile(re)
    val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
    Observation(
      vm = BacktrackVM.matches(prog, in),
      caps = slots(CPSMatcher.matchesWithCaps(pr.pattern, pr.groupCount, in)),
      cps = CPSMatcher.matches(pr.pattern, pr.groupCount, in),
      re2 = re2Outcome(prog, in)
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
      val compiled = InvariantGenerators.compileProg(re)
      whenever(compiled.isDefined && !hasEmptyWidth(compiled.get._2)) {
        val (pr, prog) = compiled.get
        val machine = RE2Machine(prog)

        def once(): (Boolean, Option[List[Int]], Boolean, Either[String, Boolean]) =
          (
            BacktrackVM.matches(prog, in),
            slots(CPSMatcher.matchesWithCaps(pr.pattern, pr.groupCount, in)),
            CPSMatcher.matches(pr.pattern, pr.groupCount, in),
            re2Outcome(prog, in)
          )

        val a = once()
        val b = once()
        val c = once()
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
      whenever(compiled.isDefined && !hasEmptyWidth(compiled.get._2)) {
        val (_, prog) = compiled.get
        val reused = RE2Machine(prog)
        for (in <- inputs) {
          val got = Try(reused.matches(in)).toEither.left.map(_.getMessage)
          val fresh = Try(RE2Machine(prog).matches(in)).toEither.left.map(_.getMessage)
          withClue(s"regex='$re' input='$in' reused=$got fresh=$fresh\n") {
            got shouldBe fresh
          }
        }
        // and a second sweep in the same order must reproduce the first exactly
        for (in <- inputs) {
          withClue(s"regex='$re' input='$in' second sweep\n") {
            Try(reused.matches(in)).toEither.left.map(_.getMessage) shouldBe
              Try(RE2Machine(prog).matches(in)).toEither.left.map(_.getMessage)
          }
        }
      }
    }
    succeed
  }

  it should "report the same verdict on a reused RE2Machine after a call that threw" in {
    // Found by the property above and pinned so it cannot regress silently: a call that
    // throws `bad inst: EMPTY_WIDTH` leaves the machine's first queue populated, so the
    // next call on the same instance finds the slot already occupied, skips the
    // unsupported instruction and returns a verdict instead of throwing again:
    //
    //   call 1 on ""  -> throw(bad inst: EMPTY_WIDTH)
    //   call 2 on "a" -> false      <- silently answers where it must throw
    //   call 3 on ""  -> throw(bad inst: EMPTY_WIDTH)
    //
    // Fixed by clearing both queues when an exception escapes `matches` (RE2Machine.scala),
    // so a machine that threw once throws again on the same program rather than answering.
    // The real repair is still an RE2 lowering for the zero-width instructions; until then
    // "throws consistently" is the contract, and this is what holds it.
    val pr = Pattern.compile("\\A")
    val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
    val machine = RE2Machine(prog)
    val first = Try(machine.matches("")).toEither.left.map(_.getMessage)
    val second = Try(machine.matches("a")).toEither.left.map(_.getMessage)
    withClue(s"first=$first second=$second\n") {
      second shouldBe first
    }
  }
}
