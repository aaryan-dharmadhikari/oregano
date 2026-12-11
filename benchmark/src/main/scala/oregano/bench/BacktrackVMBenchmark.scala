/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.bench

import org.openjdk.jmh.annotations._
import java.util.concurrent.TimeUnit

import oregano.internal.{BacktrackVM, Pattern, ProgramCompiler, Prog}

/** The runtime (non-staged) explicit-stack `BacktrackVM` matcher, per call.
  *
  * `BacktrackVM.matches` is the interpreter over `Prog` that the N-backoffs
  * design is validated against, so what is being measured here is per-call
  * overhead, not match throughput: four cases span the regimes that matter
  * for setup cost — a program with no LOOP at all, a single literal loop, a
  * loop that must backtrack, and an ambiguous loop.
  *
  * Throughput ops/ms: higher is better.
  */
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@State(Scope.Thread)
class BacktrackVMBenchmark {

  private def prog(re: String): Prog = {
    val pr = Pattern.compile(re)
    ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
  }

  // no LOOP instruction: the loop table is pure per-call overhead here
  val inAltHit    = "baz"
  val reAltHit    = "(foo|bar|baz|qux)"
  // one literal loop, forward scan
  val inLitLoop   = "a" * 64
  val reLitLoop   = "[a-z]*"
  // loop that backtracks (by width) to find the final 'd'
  val inLoopFail  = "abc" * 20
  val reLoopFail  = "(abc)*d"
  // ambiguous body: choice points pushed per iteration
  val inAmbiguous = "a" * 16 + "b"
  val reAmbiguous = "(a|aa)*b"

  val pAltHit    = prog(reAltHit)
  val pLitLoop   = prog(reLitLoop)
  val pLoopFail  = prog(reLoopFail)
  val pAmbiguous = prog(reAmbiguous)

  val jAltHit    = java.util.regex.Pattern.compile(reAltHit)
  val jLitLoop   = java.util.regex.Pattern.compile(reLitLoop)
  val jLoopFail  = java.util.regex.Pattern.compile(reLoopFail)
  val jAmbiguous = java.util.regex.Pattern.compile(reAmbiguous)

  @Setup(Level.Trial)
  def validate(): Unit = {
    def check(vm: Boolean, j: Boolean, re: String, in: String): Unit =
      assert(vm == j, s"BacktrackVM disagrees with java on /$re/ vs '$in': vm=$vm java=$j")

    check(BacktrackVM.matches(pAltHit, inAltHit),       jAltHit.matcher(inAltHit).matches(),       reAltHit, inAltHit)
    check(BacktrackVM.matches(pLitLoop, inLitLoop),     jLitLoop.matcher(inLitLoop).matches(),     reLitLoop, inLitLoop)
    check(BacktrackVM.matches(pLoopFail, inLoopFail),   jLoopFail.matcher(inLoopFail).matches(),   reLoopFail, inLoopFail)
    check(BacktrackVM.matches(pAmbiguous, inAmbiguous), jAmbiguous.matcher(inAmbiguous).matches(), reAmbiguous, inAmbiguous)
  }

  @Benchmark def vm_altHit(): Boolean       = BacktrackVM.matches(pAltHit, inAltHit)
  @Benchmark def java_altHit(): Boolean     = jAltHit.matcher(inAltHit).matches()

  @Benchmark def vm_litLoop(): Boolean      = BacktrackVM.matches(pLitLoop, inLitLoop)
  @Benchmark def java_litLoop(): Boolean    = jLitLoop.matcher(inLitLoop).matches()

  @Benchmark def vm_loopFail(): Boolean     = BacktrackVM.matches(pLoopFail, inLoopFail)
  @Benchmark def java_loopFail(): Boolean   = jLoopFail.matcher(inLoopFail).matches()

  @Benchmark def vm_ambiguous(): Boolean    = BacktrackVM.matches(pAmbiguous, inAmbiguous)
  @Benchmark def java_ambiguous(): Boolean  = jAmbiguous.matcher(inAmbiguous).matches()
}
