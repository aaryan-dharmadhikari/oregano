/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers.*

/** Invariant 4 of `docs/verification.md`: **linear scaling on pathological
  * patterns**.
  *
  * The Thompson/Pike engine (`RE2Machine`) is the one that carries the linear-time
  * claim; the backtracking engines are exponential on these patterns by
  * construction (Theorem 2, `docs/backoffs-completeness.md`) and are deliberately
  * not measured here. For each pattern the machine must
  *
  *   - return the correct (necessarily non-matching) verdict, and
  *   - keep its runtime linear in the input length: `t(2n) <= 8 * t(n)`,
  *     with a hard ceiling of 2 s per case.
  *
  * Timing on a shared, single-core-pinned box is noisy, so every figure is the
  * median of three runs after a warm-up pass, and the 8× band is four times the
  * ~2× growth a linear engine should show. The bound is not to be loosened: a
  * violation by a wide margin means the engine is doing per-position work that
  * grows, i.e. a real finding.
  *
  * JVM-only: it is a wall-clock measurement on a specific machine.
  */
class LinearScalingProperties extends AnyFlatSpec {

  private val sizes = Seq(1000, 2000, 4000)
  private val ceilingNanos: Long = 2L * 1000 * 1000 * 1000 // 2 s per case
  private val growthFactor = 8

  /** Each pattern is a classic catastrophic-backtracking trigger; on `"a" * n`
    * every one of them has the single correct answer `false` (no trailing `b`/`c`),
    * which is derived from the pattern rather than from java — java itself does not
    * finish these within any useful time. */
  private val patterns = Seq(
    "(a*)*b", "(a|aa)*c", "(a+)+b", "(a|a)*b",
    // shapes whose per-position work differs (class membership, class inside an
    // alternation, wildcard) — linearity should not depend on how the rune test is
    // spelled, only on `prog.numInst`
    "(a|[ab])*c", ".*b"
  )

  private def machineFor(re: String): RE2Machine = {
    val pr = Pattern.compile(re)
    RE2Machine(ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount))
  }

  private def medianOf3(f: => Unit): Long = {
    val ts = Array.fill(3) {
      val t0 = System.nanoTime()
      f
      System.nanoTime() - t0
    }
    ts.sorted.apply(1)
  }

  it should "stay linear on pathological patterns (t(2n) <= 8 t(n), <= 2 s per case)" in {
    val results = scala.collection.mutable.ArrayBuffer.empty[(String, Int, Long)]

    for (re <- patterns) {
      val machine = machineFor(re)
      for (n <- sizes) {
        val input = "a" * n
        var sink = false
        def run(): Unit = sink = machine.matches(input)

        // verdict first (an early bail-out would make the timing meaningless)
        withClue(s"RE2Machine verdict for '$re' on \"a\"*$n: ") {
          sink = machine.matches(input)
          sink shouldBe false
        }

        // warm-up: JIT-compile the simulation loop and grow the thread pool before
        // anything is timed
        var warm = 0
        while (warm < 5) { run(); warm += 1 }

        results += ((re, n, medianOf3(run())))
      }
    }

    println("%-12s %6s %14s".format("pattern", "n", "median (µs)"))
    for ((re, n, t) <- results) {
      println("%-12s %6d %14.1f".format(re, n, t / 1000.0))
    }

    // hard ceiling
    for ((re, n, t) <- results) {
      withClue(s"'$re' on \"a\"*$n took ${t / 1e6} ms, ceiling is 2000 ms\n") {
        t should be <= ceilingNanos
      }
    }

    // doubling bound: t(2n) <= 8 * t(n)
    for {
      re <- patterns
      i <- 0 until sizes.length - 1
      n = sizes(i)
      tn = results.find(r => r._1 == re && r._2 == n).get._3
      t2n = results.find(r => r._1 == re && r._2 == sizes(i + 1)).get._3
    } {
      withClue(
        s"'$re': t(${sizes(i + 1)}) = ${t2n / 1000.0} µs exceeds " +
          s"8 * t($n) = ${8.0 * tn / 1000.0} µs (t($n) = ${tn / 1000.0} µs)\n"
      ) {
        t2n should be <= (growthFactor.toLong * tn)
      }
    }
    succeed
  }

  it should "agree with the static analysis on how each measured loop terminates" in {
    // Invariant 4 is a wall-clock observation; `ProgAnalysis.loopSafety` is the
    // structural fact behind it. The classification is asserted per pattern rather than
    // as "all Consumes", because that is not true: the nested-nullable shapes have an
    // outer loop whose body can match empty, so the analysis calls them `Guarded` -- they
    // terminate on the runtime empty-iteration guard, and their linearity at n <= 4000 is
    // a measurement, not a corollary. Pinning the table means a change in either the
    // lowering or the analysis shows up here instead of silently changing what invariant
    // 4 is evidence for.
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
}
