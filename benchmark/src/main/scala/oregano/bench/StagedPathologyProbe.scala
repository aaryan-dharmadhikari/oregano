package oregano.bench

import oregano.regex

/** Is the *staged* (production) matcher bounded on the counted-repetition families?
  * `BacktrackVM` and `CPSMatcher` now budget and hand over; the macro-generated code
  * inlines the same backtracker with no counter, so this measures whether that path
  * needs the same treatment.
  */
object StagedPathologyProbe {
  def main(args: Array[String]): Unit = {
    val r1 = "(a?){12}b".regex
    val r2 = "(a|a?){8}b".regex
    val r3 = "[a-z]*#".regex

    for (n <- List(12, 16, 20, 22, 24)) {
      val in = "a" * n + "b"
      def t(f: => Boolean): String = {
        val t0 = System.nanoTime()
        val v  = f
        f"$v ${(System.nanoTime() - t0) / 1e6}%.3f ms"
      }
      println(f"n=$n%-3d (a?){12}b -> ${t(r1.matches(in))}")
      println(f"      n=$n%-3d (a|a?){8}b -> ${t(r2.matches(in))}")
    }
  }
}
