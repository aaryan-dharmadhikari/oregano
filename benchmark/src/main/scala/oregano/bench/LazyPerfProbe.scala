package oregano.internal

import oregano.regex
import oregano.Regex

/** Does laziness cost anything?
  *
  * A lazy loop prefers the exit, so in a Pike VM the thread that stops early has priority over the
  * one that keeps consuming. On `a*?b` over `"a" * n + "b"` every start position can re-enter the
  * body, which makes a quadratic answer look plausible; this measures staged, runtime-engine,
  * direct Pike VM and java separately, with the greedy equivalent beside each lazy row.
  *
  * Every receiver is built once, outside the timed region. An earlier draft wrote
  * `"a*?b".regex.findFirstIn(s)` inside the closure, which re-ran the macro per iteration and
  * measured compilation rather than search.
  */
object LazyPerfProbe {
    private def timeBestOf(f: => Any, warm: Int = 3, runs: Int = 5): Double = {
        var i = 0
        while (i < warm) { f; i += 1 }
        var best = Double.MaxValue
        var r    = 0
        while (r < runs) {
            val t0 = System.nanoTime()
            f
            val dt = (System.nanoTime() - t0) / 1e6
            if (dt < best) best = dt
            r += 1
        }
        best
    }

    private val sizes = List(256, 512, 1024, 2048, 4096)
    private var tag = ""
    private def series(f: String => Any, inputs: List[String]): List[Double] =
        inputs.zip(sizes).map { case (s, n) =>
            val t = timeBestOf(f(s))
            println(f"    [$tag] n=$n%5d  $t%9.3f ms")
            t
        }
    private def fmt(xs: List[Double]) = xs.map(t => f"$t%7.3f").mkString(" ")
    private def growth(xs: List[Double]) = math.pow(xs.last / xs.head, 1.0 / (sizes.length - 1))
    private def growthLabel(g: Double) = if (g < 1.3) "flat" else if (g < 2.3) "~linear" else "SUPERLINEAR"

    private def re2Finder(re: String): String => Any = {
        val compiled = Pattern.compile(re)
        val prog     = ProgramCompiler.compileRegexp(compiled.pattern, compiled.groupCount)
        (s: String) => CPSMatcher.re2FindCaps(prog, s, 0)
    }

    private def rtFinder(re: String): String => Any = {
        val rt = Regex.runtimeEngine(re)
        (s: String) => rt.findFirstIn(s)
    }

    private def row(label: String, inputs: List[String], staged: String => Any,
                    rt: String => Any, re2: String => Any, jre: String): Unit = {
        tag = "staged"
        val ts = series(staged, inputs)
        tag = "runtime"
        val tr = series(rt, inputs)
        tag = "re2"
        val tp = series(re2, inputs)
        tag = "java"
        val jp = java.util.regex.Pattern.compile(jre)
        val tj = series(s => { val m = jp.matcher(s); while (m.find()) {} }, inputs)
        val g  = growth(ts)
        println(f"$label%-22s staged  ${fmt(ts)}  growth=$g%.2f ${growthLabel(g)}")
        println(f"${" " * 22} runtime ${fmt(tr)}")
        println(f"${" " * 22} re2     ${fmt(tp)}")
        println(f"${" " * 22} java    ${fmt(tj)}")
    }

    def main(args: Array[String]): Unit = {
        val aa   = sizes.map(n => "a" * n + "b")
        val abab = sizes.map(n => "ab" * (n / 2) + "c")
        val amax = sizes.map(n => "a" * math.min(n, 2000) + "b")

        println("sizes: " + sizes)
        val lazyAb   = "a*?b".regex
        val greedyAb = "a*b".regex
        row("a*?b", aa, (s: String) => lazyAb.findFirstIn(s), rtFinder("a*?b"), re2Finder("a*?b"), "a*?b")
        row("a*b", aa, (s: String) => greedyAb.findFirstIn(s), rtFinder("a*b"), re2Finder("a*b"), "a*b")

        val lazyAbC   = "(?:ab)*?c".regex
        val greedyAbC = "(?:ab)*c".regex
        row("(?:ab)*?c", abab, (s: String) => lazyAbC.findFirstIn(s), rtFinder("(?:ab)*?c"), re2Finder("(?:ab)*?c"), "(?:ab)*?c")
        row("(?:ab)*c", abab, (s: String) => greedyAbC.findFirstIn(s), rtFinder("(?:ab)*c"), re2Finder("(?:ab)*c"), "(?:ab)*c")

        val lazyBounded = "a{0,2000}?b".regex
        row("a{0,2000}?b", amax, (s: String) => lazyBounded.findFirstIn(s), rtFinder("a{0,2000}?b"), re2Finder("a{0,2000}?b"), "a{0,2000}?b")
    }
}