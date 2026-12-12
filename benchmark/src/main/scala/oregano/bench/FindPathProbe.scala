package oregano.bench

import oregano.regex

/** Which engine is actually behind `(?:a+)+b`.findFirstIn on "b" + "a"*n?
  *
  * The Pike VM now has an unanchored find in one pass, and `BacktrackVM.find` calls it
  * first, but the measured cost did not move (13 -> 29 ms). So the staged path must not be
  * going through either. Compare them side by side rather than guess again.
  */
object FindPathProbe {
  def main(args: Array[String]): Unit = {
    val re    = if (args.nonEmpty) args(0) else "(?:a+)+b"
    val sizes = List(64, 256, 1024)

    sizes.foreach { n =>
      val in = "b" + ("a" * n)
      def best(f: => Unit): Double = {
        f
        var b = Double.MaxValue
        var i = 0
        while (i < 3) { val t0 = System.nanoTime(); f; b = math.min(b, (System.nanoTime() - t0) / 1e6); i += 1 }
        b
      }
      val staged = best { val _ = re match {
        case "(.*)*b" => "(.*)*b".regex.findFirstIn(in)
        case _        => "(?:a+)+b".regex.findFirstIn(in)
      } }
      val runtime = best { val _ = oregano.Regex.runtimeEngine(re).findFirstIn(in) }
      val jp = java.util.regex.Pattern.compile(re)
      val jvm = best { val _ = jp.matcher(in).find() }
      println(f"n=$n%5d  staged=$staged%8.3f  runtimeEngine=$runtime%8.3f  jvm=$jvm%8.3f")
    }
  }
}
