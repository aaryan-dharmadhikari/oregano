package oregano.internal

/** Why does `(.*)*b` cost 21 ms at n=256 where java costs 1.2?
  *
  * `docs/find-pathology.md` guesses O(n^2) thread churn. The Pike VM already counts visits
  * (`threadVisits`), so the guess can be checked: if visits grow quadratically the state count
  * is the problem, if they grow linearly then each visit is just expensive.
  */
object FindVisitsProbe {
  def main(args: Array[String]): Unit = {
    val cases = List("(.*)*b", "(?:a+)+b", "(a*)*b")

    cases.foreach { re =>
      val pr   = Pattern.compile(re)
      val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
      print(f"$re%-10s findFirstIn visits: ")
      List(16, 32, 64, 128, 256).foreach { n =>
        val in = "b" + ("a" * n)
        val m  = RE2Machine(prog)
        val t0 = System.nanoTime()
        val _  = m.find(in)
        val ms = (System.nanoTime() - t0) / 1e6
        print(f"n=$n%d ${m.threadVisits}%9d (${ms}%6.2fms)  ")
      }
      println()
    }
  }
}
