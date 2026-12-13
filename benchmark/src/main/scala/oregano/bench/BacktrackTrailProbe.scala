package oregano.internal

/** BacktrackVM.matches overhead on loop-heavy and loop-free programs.
  *
  * The loop-entry trail is per-run state, so this measures the direct backtracker rather than
  * the staged macro or the Pike VM. Receivers are hoisted; best of 7 after warm-up.
  */
object BacktrackTrailProbe {
    private def timeBestOf(f: => Any, warm: Int = 5, runs: Int = 7): Double = {
        var i = 0
        while (i < warm) { f; i += 1 }
        var best = Double.MaxValue
        var r = 0
        while (r < runs) {
            val t0 = System.nanoTime()
            f
            val dt = (System.nanoTime() - t0) / 1e6
            if (dt < best) best = dt
            r += 1
        }
        best
    }

    private def progOf(re: String): Prog = {
        val p = Pattern.compile(re)
        ProgramCompiler.compileRegexp(p.pattern, p.groupCount)
    }

    def main(args: Array[String]): Unit = {
        val sizes = List(256, 1024, 4096)
        val cases = List(
            ("loop-free", "abcdef", (n: Int) => "abcdef" * n),
            ("greedy", "a*b", (n: Int) => "a" * n + "b"),
            ("alt-greedy", "(a|b)*c", (n: Int) => "ab" * (n / 2) + "c"),
            ("lazy", "(a*?b*?)*?b", (n: Int) => "a" * n + "b"),
            ("lazy-alt", "(a*?|b)*?b", (n: Int) => "a" * n + "b")
        )
        for ((label, re, input) <- cases) {
            val prog = progOf(re)
            print(f"$label%-10s ")
            for (n <- sizes) {
                val in = input(n)
                val verdict = BacktrackVM.matches(prog, in)
                if (!verdict) throw new AssertionError(s"$label unexpectedly failed at n=$n")
                val t = timeBestOf(BacktrackVM.matches(prog, in))
                print(f"n=$n%5d $t%8.4f ms  ")
            }
            println()
        }
    }
}
