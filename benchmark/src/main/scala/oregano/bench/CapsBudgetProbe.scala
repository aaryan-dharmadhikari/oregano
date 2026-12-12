package oregano.internal

/** The docs say capture queries are "unbudgeted". That is only true of one case, and it is
  * worth having the numbers rather than the adverb: `budgetedCaps` hands the program to the
  * Pike VM when the budget runs out, so a capture query on an ordinary adversarial pattern
  * is bounded too. The exception is a program containing a zero-width assertion, which the
  * Pike VM cannot lower -- there `matchesWithCaps` runs the CPS matcher with no budget.
  *
  * This prints both, so the claim in docs/verification.md can be as narrow as the fact.
  */
object CapsBudgetProbe {
  def main(args: Array[String]): Unit = {
    // ordinary adversarial pattern: no zero-width assertion, so the hand-off applies
    // the character first so the prefilter passes and the engine has to work
    val ordinary = List("(a?){12}b" -> "b", "(a|a?)+c" -> "c", "(?:a+)+b" -> "b")
    // the documented exception: a zero-width assertion the Pike VM cannot lower
    val asserted = List("(\\b|a{0,3})+b" -> "b")

    def timeCaps(re: String, in: String): (String, Double) = {
      val pr = Pattern.compile(re)
      val out = CPSMatcher.matchesWithCaps(pr.pattern, pr.groupCount, in)
      var best = Double.MaxValue
      var i = 0
      while (i < 3) {
        val t0 = System.nanoTime()
        val _  = CPSMatcher.matchesWithCaps(pr.pattern, pr.groupCount, in)
        best = math.min(best, (System.nanoTime() - t0) / 1e6)
        i += 1
      }
      (if (out.isEmpty) "none" else s"${out.get.length} spans", best)
    }

    for (n <- List(16, 24, 32); (re, lit) <- ordinary) {
      val (r, ms) = timeCaps(re, lit + ("a" * n) + "z")
      println(f"$re%-12s n=$n%3d  ${r}%-10s ${ms}%8.3f ms")
    }
    for (n <- List(32, 48, 64, 96); (re, lit) <- asserted) {
      val (r, ms) = timeCaps(re, lit + ("a" * n) + "z")
      println(f"$re%-14s n=$n%3d  ${r}%-10s ${ms}%8.3f ms   (zero-width assertion)")
    }
  }
}
