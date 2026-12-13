package oregano.bench

import oregano.regex

/** `find`, not `matches`, over the pathological corpus.
  *
  * `PathologyBench` measures `matches`. After the unanchored-search rewrite, `find` is the
  * hotter path (every `findFirstIn` / `split` / `unapplySeq` goes through it), and it is the
  * one that used to restart the matcher at every position. This runs the same corpus through
  * `X.regex.findFirstIn` at doubling sizes and reports growth per step, so a family that is
  * still superlinear shows up as a growth factor rather than as a claim.
  *
  * Two families, as always: the literal absent (the prefilter may decide alone) and the
  * literal present at the front (the filter passes and the engine must search, and the match
  * cannot be found early).
  */
object FindPathologyBench {
  private val Sizes     = List(16, 32, 64, 128, 256)
  private val CaseBudget = 2000L

  private val corpus = List(
    "(?:a+)+b", "(a+)+b", "(a*)*b", "(a|aa)*c", "(a|a)*b", "(a|[ab])*c",
    "(a*)+b", "((a)*)*b", "(a?)*b", "(.*)*b", "(a*b*)*c",
    "(a{1,10}){1,10}b", "(a?){12}b", "(a|a?){8}b",
    "[a-z]*#", "(abc)*d", "a*b"
  )

  /** Best of three, on a daemon thread with a hard `get(timeout)`.
    *
    * Third time on this branch that a budget checked *after* a call has been the bug: it
    * cannot bound a call that does not return. `(a{1,10}){1,10}b` with the literal present
    * hangs forever that way, because the staged path hands it to CPS, which is exponential
    * there until its own budget -- and this bench has no Oregano-side step counter to read.
    * So: a daemon thread that is abandoned if it overruns, capped in number, exactly as the
    * java side already had to be.
    */
  private val abandoned = new java.util.concurrent.atomic.AtomicInteger(0)
  private val MaxAbandoned = 3

  private def timeMs(budget: Long)(f: => Unit): Option[Double] = {
    if (abandoned.get() >= MaxAbandoned) return None
    val ex = java.util.concurrent.Executors.newSingleThreadExecutor { r =>
      val t = new Thread(r, "find-bench"); t.setDaemon(true); t
    }
    try {
      val fut = ex.submit(new java.util.concurrent.Callable[java.lang.Double] {
        def call(): java.lang.Double = {
          var best = Double.MaxValue
          var i    = 0
          while (i < 3) {
            val t0 = System.nanoTime()
            f
            val dt = (System.nanoTime() - t0) / 1e6
            if (dt < best) best = dt
            i += 1
          }
          best
        }
      })
      try Some(fut.get(budget, java.util.concurrent.TimeUnit.MILLISECONDS).doubleValue)
      catch {
        case _: java.util.concurrent.TimeoutException =>
          fut.cancel(true); abandoned.incrementAndGet(); None
      }
    }
    finally ex.shutdownNow()
  }

  private def growth(xs: List[Double]): Double = {
    val trust = xs.filter(_ > 0.05)
    if (trust.length < 2) 0.0
    else math.pow(trust.last / trust.head, 1.0 / (trust.length - 1))
  }

  private def classify(g: Double, maxMs: Double): String =
    if (g == 0.0) "n/a"
    else if (maxMs < 1.0) "fast (<1ms)"
    else if (g < 1.3) "linear"
    else if (g < 1.8) "? superlinear"
    else if (g < 3.0) "!! steep"
    else "!!! exponential"

  def main(args: Array[String]): Unit = {
    println(s"# find pathology (sizes ${Sizes.mkString(",")}, best of 3, ms)\n")
    println("| pattern | family | find | java |")
    println("|---|---|---|---|")

    corpus.foreach { re =>
      // per pattern, not per run: three runaway cases in one family must not blank the
      // well-behaved controls that prove the harness works
      abandoned.set(0)
      val r = try Some(compileFindFirst(re)) catch { case _: Throwable => None }
      val jp = scala.util.Try(java.util.regex.Pattern.compile(re)).toOption

      List(
        "absent"  -> ((n: Int) => "a" * n),
        "present" -> ((n: Int) => "b" + ("a" * n))
      ).foreach { case (family, mk) =>
        r.foreach { f =>
          val inputs = Sizes.map(mk)
          val times = inputs.map(in => timeMs(CaseBudget)(f(in)))
          val vals  = times.flatten
          val g     = growth(vals)
          val maxMs = if (vals.isEmpty) 0.0 else vals.max
          def show(ts: List[Option[Double]]) =
            ts.map(_.map(x => f"$x%.3f").getOrElse("   --")).mkString(" ")
          val jtimes = jp.map { p =>
            inputs.map { in => timeMs(CaseBudget) { val _ = p.matcher(in).find() } }
          }
          val jshow = jtimes.map(show).getOrElse("(no java)")
          println(s"| `$re` | $family | ${show(times)} (${classify(g, maxMs)}) | $jshow |")
        }
      }
    }
  }

  /** `X.regex` needs a literal at the call site, so the corpus is enumerated. */
  private def compileFindFirst(re: String): String => Option[String] = re match {
    case "(?:a+)+b"        => "(?:a+)+b".regex.findFirstIn
    case "(a+)+b"          => "(a+)+b".regex.findFirstIn
    case "(a*)*b"          => "(a*)*b".regex.findFirstIn
    case "(a|aa)*c"        => "(a|aa)*c".regex.findFirstIn
    case "(a|a)*b"         => "(a|a)*b".regex.findFirstIn
    case "(a|[ab])*c"      => "(a|[ab])*c".regex.findFirstIn
    case "(a*)+b"          => "(a*)+b".regex.findFirstIn
    case "((a)*)*b"        => "((a)*)*b".regex.findFirstIn
    case "(a?)*b"          => "(a?)*b".regex.findFirstIn
    case "(.*)*b"          => "(.*)*b".regex.findFirstIn
    case "(a*b*)*c"        => "(a*b*)*c".regex.findFirstIn
    case "(a{1,10}){1,10}b" => "(a{1,10}){1,10}b".regex.findFirstIn
    case "(a?){12}b"       => "(a?){12}b".regex.findFirstIn
    case "(a|a?){8}b"      => "(a|a?){8}b".regex.findFirstIn
    case "[a-z]*#"         => "[a-z]*#".regex.findFirstIn
    case "(abc)*d"         => "(abc)*d".regex.findFirstIn
    case _                 => "a*b".regex.findFirstIn
  }
}
