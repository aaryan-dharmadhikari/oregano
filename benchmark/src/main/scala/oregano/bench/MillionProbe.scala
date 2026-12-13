package oregano.bench

import oregano.regex

/** What actually overflows at ~1M characters for `(a|b)*c`?
  * `docs/verification.md` records the boundary (1 047 553 survives, 1 048 576 does not) but
  * not the cause. This prints the top frames instead of guessing.
  */
object MillionProbe {
  def main(args: Array[String]): Unit = {
    val len = 1 << 20
    val re  = "(a|b)*c".regex
    val in  = "ab" * (len / 2) + "c"

    try {
      val t0 = System.nanoTime()
      val v  = re.matches(in)
      println(f"ok verdict=$v in ${(System.nanoTime() - t0) / 1e6}%.1f ms on ${in.length} chars")
    }
    catch {
      case e: StackOverflowError =>
        println(s"StackOverflowError at ${in.length} chars; top frames:")
        e.getStackTrace.take(12).foreach(f => println("  at " + f))
        // count how much of the trace is the same frame, to tell recursion depth from breadth
        val frames = e.getStackTrace
        println(s"total frames captured: ${frames.length}")
        if (frames.nonEmpty) {
          val first = frames(0).toString
          println(s"repeats of the top frame: ${frames.count(_.toString == first)}")
        }
    }
  }
}
