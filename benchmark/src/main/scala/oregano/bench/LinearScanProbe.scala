package oregano.internal

/** `(.*)*b` is still 30 ms on the staged path after `isLinearlySearchable` was taught to reject a
  * `.*` loop body. Either the predicate still says yes, or the staged search is not the loop I
  * think it is. Print the verdict and the loop bodies.
  */
object LinearScanProbe {
  def main(args: Array[String]): Unit = {
    val cases = List("(.*)*b", ".*b", "(a|b)*c", "(abc)*d", "[a-z]*#")

    cases.foreach { re =>
      val pr   = Pattern.compile(re)
      val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
      println(s"$re  isLinearlySearchable=${BacktrackingProgMatcher.isLinearlySearchable(prog)}  numInst=${prog.numInst}")
      prog.insts.zipWithIndex.foreach { case (i, n) =>
        val extra = if (i.op == InstOp.LOOP) s"   <-- LOOP body starts ${i.out}, exit ${i.arg}" else ""
        println(s"    $n ${i.op} out=${i.out} arg=${i.arg}$extra")
      }
    }
  }
}
