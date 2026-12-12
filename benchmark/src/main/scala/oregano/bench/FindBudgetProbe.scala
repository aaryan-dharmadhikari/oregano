package oregano.bench

import oregano.regex

/** Does the step budget apply per start position, making a whole-input search quadratic?
  *
  * `matches` is budgeted at max(20_000, 8 × n × program), but `find` / `findPrefixOf` try
  * every start position. If each attempt gets a fresh budget, a pathological pattern on an
  * input with no match can cost n × budget, which is quadratic and defeats the point.
  * Timings alone will not say which: the pattern and input are fixed here, only n changes.
  */
object FindBudgetProbe {
  def main(args: Array[String]): Unit = {
    val pats = List(
      ("(?:a+)+b", "b"),
      ("(a*)*b",   "b"),
      ("(a|a?)+c", "c"),
      ("a*b",      "b")
    )
    val sizes = List(64, 128, 256, 512, 1024)

    pats.foreach { case (re, lit) =>
      val r  = re match {
        case "(?:a+)+b" => "(?:a+)+b".regex
        case "(a*)*b"   => "(a*)*b".regex
        case "(a|a?)+c" => "(a|a?)+c".regex
        case _          => "a*b".regex
      }
      // two families: the literal absent (the prefilter can decide alone) and the literal
      // present but unmatchable (the filter passes and the engine has to work)
      val jp = java.util.regex.Pattern.compile(re)

      List("absent" -> ((n: Int) => "a" * n), "present" -> ((n: Int) => lit + ("a" * n))).foreach {
        case (family, mk) =>
      print(f"${re}%-10s $family%-8s find: ")
      sizes.foreach { n =>
        val in = mk(n)
        // warm up once per size so JIT does not masquerade as growth
        r.findFirstIn(in); jp.matcher(in).find()
        var bestO = Double.MaxValue
        var bestJ = Double.MaxValue
        var i = 0
        while (i < 3) {
          var t0 = System.nanoTime()
          val _  = r.findFirstIn(in)
          bestO = math.min(bestO, (System.nanoTime() - t0) / 1e6)
          t0 = System.nanoTime()
          val _  = jp.matcher(in).find()
          bestJ = math.min(bestJ, (System.nanoTime() - t0) / 1e6)
          i += 1
        }
        print(f"n=$n%d ${bestO}%7.3f/${bestJ}%6.3f  ")
      }
      println()
      }
    }
  }
}
