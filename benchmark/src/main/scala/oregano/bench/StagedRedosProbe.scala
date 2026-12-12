package oregano.bench

import oregano.regex

/** The production path on the classic ReDoS shapes. `BacktrackVM`/`CPSMatcher` now budget
  * and hand over; the staged matcher has no counter at all, so this asks whether a
  * staged `(?:a+)+b` is still exponential in input length.
  */
object StagedRedosProbe {
  def main(args: Array[String]): Unit = {
    val r1 = "(?:a+)+b".regex
    val r2 = "(a|aa)*c".regex
    val r3 = "(a*)*b".regex

    def t(f: => Boolean): String = {
      val t0 = System.nanoTime()
      val v  = f
      f"$v ${(System.nanoTime() - t0) / 1e6}%.3f ms"
    }

    // the exponential case is the FAILING one: a matching input exits as soon as it
    // succeeds, so a success-only probe says nothing about ReDoS
    for (n <- List(8, 12, 16, 18, 20, 22)) {
      // every necessary condition the prefilter knows must hold, yet the match must fail:
      // starts with 'a', ends with the required literal, contains it, long enough
      val failB = "a" * n + "bab"
      val failC = "a" * n + "cac"
      println(f"n=$n%-3d (?:a+)+b / fail -> ${t(r1.matches(failB))}")
      println(f"n=$n%-3d (a*)*b   / fail -> ${t(r3.matches(failB))}")
      println(f"n=$n%-3d (a|aa)*c / fail -> ${t(r2.matches(failC))}")
      val ok = "a" * n + "b"
      println(f"n=$n%-3d (?:a+)+b / ok   -> ${t(r1.matches(ok))}")
    }
  }
}
