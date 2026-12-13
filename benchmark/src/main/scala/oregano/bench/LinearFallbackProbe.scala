/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

/** Linear fallbacks for operations that used to run unbudgeted CPS on every start position.
  *
  * `(a+)+b` on `"a" * n + "c"` is the canonical catastrophic shape. `prefixCaps` and runtime
  * `split` now use the Pike VM, so their cost should grow linearly and never exhaust a budget.
  */
object LinearFallbackProbe {
    private def timeBestOf(f: => Any, warm: Int = 3, runs: Int = 5): Double = {
        var i = 0
        while (i < warm) { f; i += 1 }
        var best = Double.MaxValue
        var r = 0
        while (r < runs) {
            val t0 = System.nanoTime()
            f
            val dt = (System.nanoTime() - t0) / 1e6
            if (dt < best) best = dt
            r += 1
        }
        best
    }

    def main(args: Array[String]): Unit = {
        val p = Pattern.compile("(a+)+b")
        for (n <- List(256, 1024, 4096)) {
            val in = "a" * n + "c"
            val prefix = timeBestOf {
                val r = CPSMatcher.prefixCaps(p.pattern, p.groupCount, in)
                if (r.isDefined) throw new AssertionError(s"prefix unexpectedly matched at n=$n")
            }
            val rt = oregano.Regex.runtimeEngine("(a+)+b")
            val split = timeBestOf {
                val parts = rt.split(in)
                if (parts.length != 1 || parts(0) != in)
                    throw new AssertionError(s"split mismatch at n=$n: ${parts.length}")
            }
            val find = timeBestOf {
                val m = rt.findFirstIn(in)
                if (m.isDefined) throw new AssertionError(s"find unexpectedly matched at n=$n")
            }
            println(f"n=$n%5d prefixCaps=$prefix%9.4f ms split=$split%9.4f ms findFirstIn=$find%9.4f ms")
        }
    }
}
