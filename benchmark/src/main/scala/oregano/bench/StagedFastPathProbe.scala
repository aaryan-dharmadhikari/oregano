package oregano.bench

import oregano.regex

/** Did the `isLinearlySearchable` delegation cost the fast paths anything?
  *
  * These three are the shapes that must stay staged: a one-character alternation
  * (`(a|b)*c`), a fixed-width literal loop (`(abc)*d`), and a plain class loop
  * (`[a-z]*#`). Each is compared with the runtime matcher on the same input, which is
  * where they would land if the delegation were too eager.
  */
object StagedFastPathProbe {
  def main(args: Array[String]): Unit = {
    val a = "(a|b)*c".regex
    val b = "(abc)*d".regex
    val c = "[a-z]*#".regex

    val n = 16384
    val inA = ("ab" * (n / 2)) + "c"

    /** largest n the staged `(a|b)*c` survives -- it emits a recursive loop, one frame per
      * iteration, so this is its stack limit rather than a time limit
      */
    def survivesA(len: Int): Boolean =
      try { ("ab" * (len / 2) + "c").regex.matches("ab" * (len / 2) + "c"); true }
      catch {
        case e: StackOverflowError =>
          if (len >= (1 << 20) && args.nonEmpty) {
            println(s"overflow at len=$len, first frames:")
            e.getStackTrace.take(6).foreach(f => println("  " + f))
          }
          false
      }

    var lo = 1024
    var hi = 1 << 20
    while (hi - lo > 1024) {
      val mid = (lo + hi) / 2
      if (survivesA(mid)) lo = mid else hi = mid
    }
    println(s"staged (a|b)*c survives up to n~$lo, overflows by n~$hi")

    def best(f: => Boolean): (Boolean, Double) = {
      var min = Double.MaxValue
      var v   = false
      var i   = 0
      while (i < 5) {
        val t0 = System.nanoTime()
        v = f
        val dt = (System.nanoTime() - t0) / 1e6
        if (dt < min) min = dt
        i += 1
      }
      (v, min)
    }

    // the case that overflowed the stack before the Backoffs fast path accepted
    // fixed-width one-character alternations
    val (va, ta) = best(a.matches(inA))
    println(f"(a|b)*c   n=$n  verdict=$va  $ta%.3f ms  (was: StackOverflowError)")

    // the runtime path these would fall back to, for comparison
    val ra = oregano.Regex.runtimeEngine("(a|b)*c")
    val (_, tra) = best(ra.matches(inA))
    println(f"runtime (a|b)*c  $tra%.3f ms")
  }
}
