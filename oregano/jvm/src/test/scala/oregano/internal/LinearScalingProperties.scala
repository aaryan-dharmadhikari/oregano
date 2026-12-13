/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers.*

/** Invariant 4 of `docs/verification.md`: **linear scaling on pathological patterns**.
  *
  * The Thompson/Pike engine (`RE2Machine`) is the one that carries the linear-time claim;
  * the backtracking engines are exponential on these patterns by construction (Theorem 2,
  * `docs/backoffs-completeness.md`) and are deliberately not measured here.
  *
  * The assertion is on **work**, not on wall-clock time. `RE2Machine.threadVisits` counts
  * the queue entries the simulation examines -- deterministic for a given (pattern, input)
  * and exactly what "linear" is a claim about. Timing was tried first and abandoned: on
  * this box the same pattern measured 63/740/196 µs across three sizes, then
  * 185/364/487/977/308/613 µs across six, both non-monotonic, because the core is shared.
  * A growth bound on numbers like those asserts nothing about the engine.
  *
  * For each pattern: the verdict must be correct (necessarily non-matching), the visit
  * count must grow at most 8× per doubling -- four times the 2× a linear engine shows --
  * and the elapsed time is printed for information but never asserted.
  *
  * JVM-only: it reads an internal counter of a JVM engine.
  */
class LinearScalingProperties extends AnyFlatSpec {

  private val sizes = Seq(1000, 2000, 4000, 8000)
  private val growthFactor = 8

  /** Each pattern is a classic catastrophic-backtracking trigger; on `"a" * n` every one
    * of them has the single correct answer `false` (no trailing `b`/`c`), which is derived
    * from the pattern rather than from java -- java itself does not finish these. */
  private val patterns = Seq(
    "(a*)*b", "(a|aa)*c", "(a+)+b", "(a|a)*b",
    // shapes whose per-position work differs (class membership, class inside an
    // alternation, wildcard) -- linearity should not depend on how the rune test is
    // spelled, only on `prog.numInst`
    "(a|[ab])*c", ".*b"
  )

  private def machineFor(re: String): RE2Machine = {
    val pr = Pattern.compile(re)
    RE2Machine(ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount))
  }

  it should "visit at most 8x as many threads per doubling of the input" in {
    val rows = scala.collection.mutable.ArrayBuffer.empty[(String, Int, Long, Double)]

    for (re <- patterns) {
      for (n <- sizes) {
        val input = "a" * n
        val machine = machineFor(re)

        var sink = false
        withClue(s"RE2Machine verdict for '$re' on \"a\"*$n: ") {
          sink = machine.matches(input)
          sink shouldBe false
        }

        val before = machine.threadVisits
        val t0 = System.nanoTime()
        sink = machine.matches(input)
        val micros = (System.nanoTime() - t0) / 1000.0
        val visits = machine.threadVisits - before

        rows += ((re, n, visits, micros))
        println(f"$re%-12s n=$n%6d visits=$visits%8d  $micros%10.1f us (informational)")
      }
    }

    // the assertion: visit growth per doubling
    for {
      re <- patterns
      i <- 0 until sizes.length - 1
      n = sizes(i)
      vn = rows.find(r => r._1 == re && r._2 == n).get._3
      v2n = rows.find(r => r._1 == re && r._2 == sizes(i + 1)).get._3
    } {
      withClue(
        s"'$re': visits(${sizes(i + 1)}) = $v2n exceeds " +
          s"8 * visits($n) = ${growthFactor * vn} (visits($n) = $vn)\n"
      ) {
        v2n should be <= (growthFactor.toLong * vn)
      }
    }
    succeed
  }

  it should "agree with the static analysis on how each measured loop terminates" in {
    // Invariant 4 is a work measurement; `ProgAnalysis.loopSafety` is the structural fact
    // behind it. The classification is asserted per pattern rather than as "all Consumes",
    // because that is not true: the nested-nullable shapes have an outer loop whose body can
    // match empty, so the analysis calls them `Guarded` -- they terminate on the runtime
    // empty-iteration guard. Pinning the table means a change in either the lowering or the
    // analysis shows up here instead of silently changing what invariant 4 is evidence for.
    val expected: Map[String, List[ProgAnalysis.LoopKind]] = Map(
      "(a*)*b"     -> List(ProgAnalysis.LoopKind.Consumes, ProgAnalysis.LoopKind.Guarded),
      "(a|aa)*c"   -> List(ProgAnalysis.LoopKind.Consumes),
      "(a+)+b"     -> List.fill(3)(ProgAnalysis.LoopKind.Consumes),
      "(a|a)*b"    -> List(ProgAnalysis.LoopKind.Consumes),
      "(a|[ab])*c" -> List(ProgAnalysis.LoopKind.Consumes),
      ".*b"        -> List(ProgAnalysis.LoopKind.Consumes)
    )
    val actual = for (re <- patterns) yield {
      val pr = Pattern.compile(re)
      val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
      val findings = ProgAnalysis.loopSafety(prog)
      info(s"$re -> ${findings.map(_.kind).mkString(", ")}  [${findings.map(_.describe).mkString("; ")}]")
      re -> findings.map(_.kind)
    }
    for ((re, kinds) <- actual) {
      withClue(s"'$re' classified as $kinds\n") {
        kinds shouldBe expected(re)
      }
    }
  }

  it should "stay bounded on counted repetition over a nullable body" in {
    // `docs/pathology-report.md`: the two families the prefilter cannot help with, because
    // the input contains the required literal. Both are exponential for a raw backtracker
    // (247x and 448x per two characters) and linear for RE2Machine, so both backtracking
    // entry points run under a step budget and hand over when it is exhausted.
    val cases = List("(a?){12}b", "(a|a?){8}b", "(a|a?){10}b")
    val n     = 24

    cases.foreach { re =>
      val pat   = Pattern.compile(re).pattern
      val prog  = ProgramCompiler.compileRegexp(pat, Pattern.compile(re).groupCount)
      val input = "a" * n + "b"

      val jre    = java.util.regex.Pattern.compile(re).matcher(input).matches()
      val linear = RE2Machine(prog).matches(input)
      val vm     = BacktrackVM.matches(prog, input)
      val cps    = CPSMatcher.matches(pat, Pattern.compile(re).groupCount, input)

      // the hand-off must not change the verdict
      assert(linear == jre, s"$re: RE2Machine $linear vs java $jre")
      assert(vm == jre, s"$re: BacktrackVM fell back and disagreed: $vm vs java $jre")
      assert(cps == jre, s"$re: CPSMatcher fell back and disagreed: $cps vs java $jre")

      // and it must actually hand over rather than grind: both are within a factor of the
      // linear engine's own cost plus the budget burn, so a 100 ms ceiling is loose by ~100x
      def timed(f: => Boolean): Double = { val t0 = System.nanoTime(); f; (System.nanoTime() - t0) / 1e6 }
      val tVm  = timed(BacktrackVM.matches(prog, input))
      val tCps = timed(CPSMatcher.matches(pat, Pattern.compile(re).groupCount, input))
      assert(tVm < 100.0, s"$re: BacktrackVM took $tVm ms, budget not bounding the search")
      assert(tCps < 100.0, s"$re: CPSMatcher took $tCps ms, budget not bounding the search")
    }
  }

  it should "keep the staged matcher bounded on the classic ReDoS shapes" in {
    // The staged matcher inlines the backtracker, so it had no step budget at all. It now
    // refuses to stage a program whose loop body is ambiguous or nested
    // (`BacktrackingProgMatcher.isLinearlySearchable`) and delegates to the runtime matcher,
    // which budgets and hands over to the linear engine. The inputs below satisfy every
    // necessary condition the prefilter knows -- they start with 'a', end with the required
    // literal and contain it -- so the prefilter cannot hide an exponential search.
    import oregano.regex

    val big   = "a" * 22
    val failB = big + "bab"
    val failC = big + "cac"

    def timed(f: => Boolean): (Boolean, Double) = {
      val t0 = System.nanoTime()
      val v  = f
      (v, (System.nanoTime() - t0) / 1e6)
    }

    Seq(
      ("(?:a+)+b".regex, failB),
      ("(a*)*b".regex, failB),
      ("(a|aa)*c".regex, failC)
    ).foreach { case (r, in) =>
      // warm the JIT, then measure
      r.matches(in)
      val (v, ms) = timed(r.matches(in))
      assert(v == false, s"$in should not match")
      assert(ms < 500.0, s"staged matcher took $ms ms: it is not bounded")
    }
  }
}
