package oregano.internal

/** The case CI flagged while an unrelated experiment was in flight:
  *
  *   `(\A(z*)[ac]*|z){2}` over "z" -- java false, BacktrackVM/CPS true?
  *
  * `\A` is InputStart: it may only hold at position 0, so the second iteration of `{2}` cannot
  * match. If both engines say true, the counted repetition is re-anchoring, which would also be
  * the explanation for the CI failure that was attributed to a change to `isLinearlySearchable`
  * (a predicate this path does not use).
  */
object RepAnchorProbe {
  def main(args: Array[String]): Unit = {
    val cases = List(
      "(\\A(z*)[ac]*|z){2}" -> "z",
      "(\\A(z*)[ac]*|z){2}" -> "za",
      "(\\A(z*)[ac]*|z)"    -> "z",
      "(\\A[ac]*|z){2}"     -> "z",
      "(\\A(z*)|z){2}"      -> "z",
      "(\\A|z){2}"          -> "z",
      "(\\A(z*)[ac]*|z){1}" -> "z",
      "(\\A(z*)[ac]*|z){2}" -> "zz"
    )

    cases.foreach { case (re, in) =>
      val pr   = Pattern.compile(re)
      val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
      val jv   = java.util.regex.Pattern.compile(re).matcher(in).matches()
      val vm   = BacktrackVM.matches(prog, in)
      val cps  = CPSMatcher.matches(pr.pattern, pr.groupCount, in)
      val flag = if (vm == jv && cps == jv) "ok  " else "DIFF"
      println(s"$flag $re | input=$in | java=$jv vm=$vm cps=$cps")
    }
  }
}
