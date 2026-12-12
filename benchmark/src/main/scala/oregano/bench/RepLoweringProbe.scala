package oregano.internal

/** Which large counted repetitions can the Pike VM lower at all?
  *
  * `re2FindCaps` returns `None` when the program could not be lowered (and catches `Throwable` to
  * say so), which `Option.flatten` silently conflates with "ran and found nothing". That distinction
  * matters for `a{0,2000}?b`: its expanded ALT chain may be too deep to recurse through.
  */
object RepLoweringProbe {
    def main(args: Array[String]): Unit = {
        val patterns = List(
            "a{0,2000}?b", "a{0,2000}b", "a{2000}b", "(a|b){500}c", "(a|b){2000}c",
            "a{0,100}?b", "a{0,500}?b", "(ab){1000}c"
        )
        for (re <- patterns) {
            val c    = Pattern.compile(re)
            val prog = ProgramCompiler.compileRegexp(c.pattern, c.groupCount)
            val in   = "a" * 256 + "b"
            val t0   = System.nanoTime()
            val res  = CPSMatcher.re2FindCaps(prog, in, 0)
            val ms   = (System.nanoTime() - t0) / 1e6
            val verdict = res match {
                case None          => "COULD NOT LOWER"
                case Some(None)    => "lowered, no match"
                case Some(Some(c)) => s"lowered, match ${(c(0), c(1))}"
            }
            println(f"${re}%-16s insts=${prog.numInst}%6d  $verdict  $ms%8.1f ms")
            Console.flush()
        }
    }
}
