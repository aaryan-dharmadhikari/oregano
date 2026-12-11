/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers.*
import org.scalatestplus.scalacheck.ScalaCheckPropertyChecks

import scala.util.{Failure, Success, Try}

/** Invariant 1 of `docs/verification.md`: **engine agreement**.
  *
  * For every (pattern, input) drawn from the supported subset, the independent
  * realisations of a full match must agree:
  *
  *   - `BacktrackVM`  — explicit choice-point stack over the Prog IR (runtime),
  *   - `CPSMatcher`   — continuation-passing matcher over `Pattern` (runtime),
  *   - `RE2Machine`   — Thompson/Pike NFA simulation over the Prog IR (runtime),
  *   - `java.util.regex.Pattern.matches` — the external oracle.
  *
  * The engines are structurally unrelated (stack of alternative PCs vs. staged
  * continuations vs. a thread list), so agreement is not a tautology: it says the
  * Prog lowering, the greedy/leftmost-first precedence rules and the anchoring
  * convention are the same in all three. JVM-only because `java.util.regex` is
  * the oracle.
  *
  * **This suite records a real defect in `RE2Machine`.** The linear engine drops
  * every lower-priority thread as soon as *any* thread reaches `MATCH` — even when
  * that is before end-of-input and therefore not an accepted (anchored) match.
  * `RE2Machine("a|ab")("ab")` is `false` where `java`/`BacktrackVM`/`CPSMatcher` all
  * say `true`: the left alternative matches the proper prefix "a", the engine cuts
  * the queue there, and the right alternative (which would match the whole input)
  * is discarded. The two checks that describe this are `pendingUntilFixed` so they
  * stay executable and keep the build green while the bug is unfixed; they start
  * *failing*, prompting their own removal, as soon as `RE2Machine` is corrected.
  * See `docs/verification.md` §1 and §6.
  */
class EngineAgreementProperties extends AnyFlatSpec with ScalaCheckPropertyChecks {

  implicit override val generatorDrivenConfig: PropertyCheckConfiguration =
    PropertyCheckConfiguration(minSuccessful = 300)

  /** Run one engine, recording a crash as a distinct outcome instead of letting it
    * masquerade as a skipped case. */
  private def verdict(engine: String)(f: => Boolean): Either[String, Boolean] =
    Try(f) match {
      case Success(b) => Right(b)
      case Failure(e) => Left(s"$engine threw ${e.getClass.getName}: ${e.getMessage}")
    }

  /** All three engines plus the oracle for one case; `None` if the front end or java
    * rejects the generated pattern. */
  private def observe(re: String, in: String): Option[(Either[String, Boolean], Either[String, Boolean], Either[String, Boolean], Boolean)] = {
    val parsed = Try {
      val pr = Pattern.compile(re)
      val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
      (
        verdict("BacktrackVM")(BacktrackVM.matches(prog, in)),
        verdict("CPSMatcher")(CPSMatcher.matches(pr.pattern, pr.groupCount, in)),
        verdict("RE2Machine")(RE2Machine(prog).matches(in))
      )
    }
    for {
      engines <- parsed.toOption
      oracle <- Try(java.util.regex.Pattern.matches(re, in)).toOption
    } yield (engines._1, engines._2, engines._3, oracle)
  }

  // ── the verified part: the backtracking engines agree with java ──

  it should "agree with java.util.regex on full match (BacktrackVM and CPSMatcher)" in {
    var accepted = 0
    var rejected = 0

    forAll(InvariantGenerators.genRegex, InvariantGenerators.genInput) { (re, in) =>
      observe(re, in).foreach { (vm, cps, _, jre) =>
        if (jre) accepted += 1 else rejected += 1

        withClue(s"regex='$re' input='$in' java=$jre vm=$vm cps=$cps\n") {
          vm shouldBe Right(jre)
          cps shouldBe Right(jre)
        }
      }
    }

    // Non-vacuity: an agreement property is worthless if every generated case is a
    // non-match (or every one a match).
    withClue(s"generated sample must contain both accepting and rejecting cases (accepted=$accepted rejected=$rejected)\n") {
      accepted should be > 0
      rejected should be > 0
    }
    succeed
  }

  it should "agree with java.util.regex on long inputs for fixed-width and one-level loops" in {
    // Deliberately a FIXED list, not a generated ladder. Widening the inputs of
    // *generated* patterns is not a sound design here: the backtracking engines (and
    // java.util.regex itself) are exponential on nested ambiguous loops, so a random
    // pattern like `((a*)*)*b` on 16 characters does not finish — this suite hung for
    // over twelve minutes of CPU before the ladder was replaced. These eight cases are
    // all fixed-width or single-level loops, where the search is polynomial, and they
    // exercise the part that only long inputs reach: the Backoffs `(width, count)`
    // arithmetic over a run of dozens/hundreds of iterations, and the exit continuation
    // at every prefix of that run.
    val cases = Seq(
      ("(ab)*c", "ab" * 60 + "c", true),
      ("(ab)*c", "ab" * 60, false),          // no trailing c: must backtrack the whole run
      ("a*b", "a" * 300 + "b", true),
      ("a*b", "a" * 300, false),
      ("(?:ab)*c", "ab" * 40 + "c", true),
      ("(ab)+c", "ab" * 40 + "c", true),
      ("(a|b)*c", "ab" * 40 + "c", true),
      ("[abc]*", "abc" * 40, true)
    )
    for ((re, in, expected) <- cases) {
      val jre = java.util.regex.Pattern.matches(re, in)
      withClue(s"regex='$re' input of length ${in.length} java=$jre\n") {
        jre shouldBe expected
        BacktrackVM.matches(InvariantGenerators.compileProg(re).get._2, in) shouldBe jre
        val pr = Pattern.compile(re)
        CPSMatcher.matches(pr.pattern, pr.groupCount, in) shouldBe jre
        if (!re.contains("|")) {
          val _ = assert(
            RE2Machine(InvariantGenerators.compileProg(re).get._2).matches(in) == jre,
            "RE2Machine disagreed with java on an alternation-free pattern"
          )
        }
      }
    }
    succeed
  }

  // ── the linear engine: only fixed corpora, no generated-domain claim ──

  // There is deliberately no generated "RE2Machine agrees with java" property here.
  // An earlier version restricted it to alternation-free patterns, on the strength of
  // a 361-case sample with no mismatch; that restriction is false. The defect is not
  // about `|`: it fires whenever a MATCH thread sits ahead of a still-live thread in
  // the priority order at a mid-input position, which nested loops reach without any
  // alternation. Counterexample: `b*(([b][a]))*` on "ba" — the `b*` exit chain places
  // MATCH before the thread that consumes "a", so the cut discards the only thread
  // that could finish the match. The linear engine therefore has no green
  // agreement claim; what it has is the fixed long-input corpus below, the fixed
  // hand-written corpora in RuntimeLinearMatcherTests, and the pending checks.

  // ── the known violation, kept executable ──

  it should "reproduce the known RE2Machine queue-cut defect (two minimal counterexamples)" in {
    pendingUntilFixed {
      // (1) alternation: the left alternative matches the proper prefix "a"; when it
      // reaches MATCH at position 1 (before end-of-input) the engine cuts the queue,
      // discarding the right alternative, which would have matched the whole input.
      val _ = assert(
        RE2Machine(InvariantGenerators.compileProg("a|ab").get._2).matches("ab"),
        "RE2Machine dropped the right alternative of a|ab on \"ab\""
      )
      // (2) no alternation at all: the same cut, reached through nested loops.
      val _ = assert(
        RE2Machine(InvariantGenerators.compileProg("b*(([b][a]))*").get._2).matches("ba"),
        "RE2Machine dropped the thread that consumes \"a\" in b*(([b][a]))* on \"ba\""
      )
    }
  }

  it should "agree with java.util.regex in RE2Machine on the full generated domain (known violation)" in {
    pendingUntilFixed {
      forAll(InvariantGenerators.genRegex, InvariantGenerators.genInput) { (re, in) =>
        observe(re, in).foreach { (_, _, re2, jre) =>
          withClue(s"regex='$re' input='$in' java=$jre re2=$re2\n") {
            // The other two engines are asserted by the suite's green checks, so a
            // failure here is a RE2Machine disagreement, not a VM/CPS regression.
            re2 shouldBe Right(jre)
          }
        }
      }
    }
  }
}
