package oregano.internal

import oregano.regex

/** The staged *search* repeats one attempt per start position. For a loop body that can consume
  * the rest of the input, each of those attempts can scan to the end, which is quadratic --
  * measured for `(.*)*b` and fixed by refusing to stage a `.` body.
  *
  * A character class is the same shape: `[a-z]*#` can consume everything before failing on `#`.
  * The earlier find-pathology run could not see it because its "literal present" family prefixed a
  * `b` that `#`-patterns never use, so the prefilter rejected every case. This measures the
  * genuinely-present input `"a" * n + "#"`.
  */
object ClassLoopFindProbe {
  def main(args: Array[String]): Unit = {
    def best(reps: Int)(f: => Unit): Double = {
      var best = Double.MaxValue
      var i    = 0
      while (i < reps) {
        val t0 = System.nanoTime()
        f
        val dt = (System.nanoTime() - t0) / 1e6
        if (dt < best) best = dt
        i += 1
      }
      best
    }

    val cases: List[(String, Int => String)] = List(
      "[a-z]*#"     -> (n => "a" * n + "#"),
      "([a-z]*)*#"  -> (n => "a" * n + "#"),
      "(a*)*b"      -> (n => "a" * n + "b"),
      "(a|b)*c"     -> (n => "ab" * (n / 2) + "c")
    )

    cases.foreach { case (re, mk) =>
      val r     = re match {
        case "[a-z]*#"    => "[a-z]*#".regex
        case "([a-z]*)*#" => "([a-z]*)*#".regex
        case "(a*)*b"     => "(a*)*b".regex
        case _            => "(a|b)*c".regex
      }
      val sizes = List(512, 1024, 2048, 4096, 8192)
      val times = sizes.map { n =>
        val in = mk(n)
        val _  = r.findFirstIn(in) // warm
        best(3) { val _ = r.findFirstIn(in) }
      }
      // sizes double, so linear-in-n shows as 2.0 per step and quadratic as 4.0; a flat
      // algorithm shows 1.0. Labelling 1.7 as "superlinear" read a linear series as a defect.
      val growth = math.pow(times.last / times.head, 1.0 / (sizes.length - 1))
      val label  = if (growth < 1.3) "flat" else if (growth < 2.3) "~linear" else "SUPERLINEAR"
      println(f"$re%-12s ${times.map(t => f"$t%8.3f").mkString(" ")}   growth=$growth%4.2f  $label")
    }
  }
}
