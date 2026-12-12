package oregano.bench

import oregano.internal.{BacktrackVM, CPSMatcher, ProgramCompiler, RE2Machine, Pattern => OPattern}

import java.util.regex.{Pattern as JPattern}

/** A diagnostic bench, not a JMH suite: it is meant to *find* pathological cases and
  * say why they are pathological, so that optimisations can be aimed at them.
  *
  * For every pattern it runs a growth sweep over input length on two input families:
  *
  *   - `no-literal`: `"a" * n`, which does NOT contain the pattern's required literal,
  *     so any prefilter that exists rejects it before the engine runs.
  *   - `with-literal`: `"a" * n + "b"`, which does contain it, so the prefilter passes
  *     and the engine does the real work. This is the family that shows whether an
  *     optimisation is a *filter* or an *algorithm*.
  *
  * Growth is reported as the factor between consecutive sizes; a linear engine doubles
  * when the input doubles, so any factor above ~2 per doubling is superlinear and
  * anything above ~8 is treated as pathological. Each case is also run against
  * `java.util.regex` for reference, with a deadline so a java hang does not stall the
  * report.
  *
  * Run: `sbt "benchmark/runMain oregano.bench.PathologyBench"`
  */
object PathologyBench {

  private val Sizes      = List(8, 10, 12, 14, 16)
  private val TimeBudget = 1500L // ms for one *whole* case before it is abandoned
  private val JavaBudget = 300L  // ms for one java run

  private val corpus = List(
    // --- the documented worst cases ---
    "(?:a+)+b", "(a+)+b", "(a*)*b", "(a|aa)*c", "(a|a)*b", "(a|[ab])*c", ".*b",
    // --- variations on the same shape ---
    "(a*)+b", "((a)*)*b", "(a?)*b", "(?:a|a?)*b", "(.*)*b", "(a*b*)*c",
    "(a|ab)*c", "(a|b|ab)*c", "(ab|a)*c", "(a+)+(b+)c", "(?:(?:a)+)+b",
    // --- counted repetitions over nullable bodies ---
    "(a{1,10}){1,10}b", "(a?){12}b", "(a|a?){8}b",
    // --- the well-behaved controls ---
    "[a-z]*#", "(abc)*d", "(ab)*c", "a*b", "(a|b)*#"
  )

  private def compile(re: String): Option[(OPattern, oregano.internal.Prog, Int)] =
    scala.util.Try {
      val pr = OPattern.compile(re)
      (pr.pattern, ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount), pr.groupCount)
    }.toOption

  /** best-of-three wall clock, in ms; `None` if it overran the per-case budget. */
  private def timeMs(reps: Int, budget: Long)(f: => Boolean): Option[Double] = {
    var best = Double.MaxValue
    var i    = 0
    while (i < reps) {
      val t0 = System.nanoTime()
      val _  = f
      val dt = (System.nanoTime() - t0) / 1e6
      if (dt < best) best = dt
      if (best > budget) return None
      i += 1
    }
    Some(best)
  }

  private def javaVerdict(jp: JPattern, in: String): Option[Double] =
    timeMs(1, JavaBudget) { jp.matcher(in).matches() }

  /** Growth over the *last* two sizes where the timer is trustworthy: below ~0.05 ms a
    * ratio is mostly jitter, and a first size that has not yet hit a fallback budget
    * would otherwise produce a huge ratio from a constant-time tail.
    */
  private def growth(xs: List[Double]): Double = {
    val trust = xs.filter(_ > 0.05)
    if (trust.length < 2) 0.0
    else {
      val List(a, b) = trust.takeRight(2)
      if (a <= 0.0) 1.0 else b / a
    }
  }

  private def classify(f: Double, maxMs: Double): String =
    if (f == 0.0) "n/a"
    else if (maxMs < 0.1) "fast (<0.1ms)"
    else if (f < 1.6) "linear"
    else if (f < 3.5) "? superlinear"
    else if (f < 8.0) "!! steep"
    else "!!! exponential"

  def main(args: Array[String]): Unit = {
    println(s"# pathology report (sizes ${Sizes.mkString(",")}, best of 3, ms)\n")
    val rows = scala.collection.mutable.ArrayBuffer.empty[String]

    corpus.foreach { re =>
      compile(re) match {
        case None => println(s"$re  -- does not compile\n")
        case Some((pat, prog, groups)) =>
          val jp = scala.util.Try(JPattern.compile(re)).toOption

          val families: List[(String, Int => String)] = List(
            "no-literal"   -> ((n: Int) => "a" * n),
            "with-literal" -> ((n: Int) => "a" * n + "b")
          )
          families.foreach {
            case (family, mk) =>
              val inputs = Sizes.map(n => mk(n))
              def sweep(f: String => Boolean): (List[Option[Double]], Double, String) = {
                val times = inputs.map(in => timeMs(3, TimeBudget)(f(in)))
                val vals  = times.flatten
                val g     = growth(vals)
                val maxMs = if (vals.isEmpty) 0.0 else vals.max
                (times, g, classify(g, maxMs))
              }

              val (tCps, gCps, cCps) = sweep(in => CPSMatcher.matches(pat, groups, in))
              val (tVm, gVm, cVm)    = sweep(in => BacktrackVM.matches(prog, in)) // budgeted: falls back to RE2
              val (tRe2, gRe2, cRe2) = sweep(in => { val m = RE2Machine(prog); m.matches(in) })
              val tJava = jp.map(j => inputs.map(in => javaVerdict(j, in)))

              def show(ts: List[Option[Double]]): String =
                ts.map(_.map(x => f"$x%.3f").getOrElse("  --")).mkString(" ")
              def jshow(ts: Option[List[Option[Double]]]): String =
                ts.map(l => l.map(_.map(x => f"$x%.3f").getOrElse("  --")).mkString(" ")).getOrElse("(no java)")

              val line =
                f"| `$re` | $family | $cCps ($gCps%.1f) | $cVm ($gVm%.1f) | $cRe2 ($gRe2%.1f) | ${jshow(tJava)} |"
              rows += line
              println(s"$re [$family]")
              println(s"  cps  ${show(tCps)}   growth ${gCps}%.2f  $cCps")
              println(s"  vm   ${show(tVm)}   growth $gVm%.2f  $cVm")
              println(s"  re2  ${show(tRe2)}   growth $gRe2%.2f  $cRe2")
              println(s"  java ${jshow(tJava)}")
              println()
          }
      }
    }

    println("## summary table\n")
    println("| pattern | family | CPS | BacktrackVM | RE2Machine | java |")
    println("|---|---|---|---|---|---|")
    rows.foreach(println)
  }

}
