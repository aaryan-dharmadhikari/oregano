package oregano.internal

import oregano.regex

/** Where do the 21 ms in `(.*)*b`.findFirstIn actually go?
  *
  * `docs/find-pathology.md` guessed O(n^2) thread churn; `FindVisitsProbe` disproved that
  * (1 549 visits at n=256, i.e. 6n). So the cost is around the machine, not in it. This
  * separates the three candidates: constructing the Regex (which compiles the program),
  * constructing the Pike VM, and the search itself.
  */
object FindCostProbe {
  def main(args: Array[String]): Unit = {
    val cases = List("(.*)*b", "(?:a+)+b")

    def timeN(reps: Int)(f: => Unit): Double = {
      var best = Double.MaxValue
      var i = 0
      while (i < reps) {
        val t0 = System.nanoTime()
        f
        val dt = (System.nanoTime() - t0) / 1e6
        if (dt < best) best = dt
        i += 1
      }
      best
    }

    cases.foreach { re =>
      for (n <- List(64, 256)) {
        val in   = "b" + ("a" * n)
        val pr   = Pattern.compile(re)
        val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)

        // 1. construct the whole runtime Regex (parses + compiles) -- per-call in my earlier probe
        val build   = timeN(3) { val _ = oregano.Regex.runtimeEngine(re) }
        // 2. hoisted instance: construction once, then each call is only a search
        val rt      = oregano.Regex.runtimeEngine(re)
        val call    = timeN(3) { val _ = rt.findFirstIn(in) }
        // 3. the machine alone, construction inside
        val machine = timeN(3) { val m = RE2Machine(prog); val _ = m.find(in) }
        // 4. the machine hoisted, search only
        val m4      = RE2Machine(prog)
        val search  = timeN(3) { val _ = m4.find(in) }
        // 5. capsFind straight through CPSMatcher, i.e. what runtimeEngine.findFirstIn calls
        val caps    = timeN(3) { val _ = CPSMatcher.re2FindCaps(prog, in, 0) }

        // the staged path, which is what X.regex uses when the shape is linearly searchable:
        // hoisted (a user's `val r = ...; r.findFirstIn(x)`) versus a fresh receiver per call
        val stagedHoisted: String => Option[String] = re match {
          case "(.*)*b" => { val r = "(.*)*b".regex; r.findFirstIn }
          case _        => { val r = "(?:a+)+b".regex; r.findFirstIn }
        }
        val stagedBuilt = timeN(3) { val _ = { re match {
          case "(.*)*b" => "(.*)*b".regex
          case _        => "(?:a+)+b".regex
        } } }
        val stagedWarm = stagedHoisted(in) // warm the lazy parts
        locally {
          val r  = re match { case "(.*)*b" => "(.*)*b".regex; case _ => "(?:a+)+b".regex }
          def once(): Double = { val t0 = System.nanoTime(); val _ = r.findFirstIn(in); (System.nanoTime() - t0) / 1e6 }
          println(f"REPEAT $re%-10s n=$n%4d first=${
            once()}%7.3f second=${once()}%7.3f third=${once()}%7.3f")
        }
        val stagedCall = timeN(3) { val _ = stagedHoisted(in) }
        val parse = timeN(3) { val _ = Pattern.compile(re) }
        val compile = timeN(3) { val p = Pattern.compile(re); val _ = ProgramCompiler.compileRegexp(p.pattern, p.groupCount) }
        val fresh = timeN(3) { val _ = oregano.Regex.runtimeEngine(re).findFirstIn(in) }
        println(f"construct $re%-10s n=$n%4d parse=$parse%7.3f parse+prog=$compile%7.3f freshRuntimeCall=$fresh%7.3f")
        println(f"$re%-10s n=$n%4d  stagedBuild=$stagedBuilt%7.3f  stagedHoisted=$stagedCall%7.3f  build=$build%7.3f  hoistedCall=$call%7.3f  machine=$machine%7.3f  searchOnly=$search%7.3f  re2FindCaps=$caps%7.3f")
      }
    }
  }
}
