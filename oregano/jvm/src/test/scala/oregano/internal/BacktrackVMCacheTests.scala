/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers.*

/** Guards the per-`Prog` loop table cached for `BacktrackVM`: it must be the same
  * object on every read (so `matches` really does skip rebuilding it), it must equal
  * a freshly computed mapping, and it must still drive the empty-iteration guard
  * correctly (checked differentially against the CPS engine).
  */
class BacktrackVMCacheTests extends AnyFlatSpec {

  private def prog(re: String): Prog = {
    val pr = Pattern.compile(re)
    ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
  }

  /** The per-call computation the cache replaces, kept as the oracle. */
  private def freshLoopTable(p: Prog): (Array[Int], Int) = {
    val ids = new Array[Int](p.numInst)
    var n = 0
    var i = 0
    while (i < p.numInst) {
      if (p.getInst(i).op == InstOp.LOOP) { ids(i) = n; n += 1 }
      i += 1
    }
    (ids, n)
  }

  private def allStrings(alphabet: String, maxLen: Int): Seq[String] = {
    val chars = alphabet.map(_.toString)
    def go(len: Int): Seq[String] =
      if (len == 0) Seq("")
      else for { p <- go(len - 1); c <- chars } yield p + c
    (0 to maxLen).flatMap(go)
  }

  private val loopHeavy = Seq("(a|aa)*b", "([ab]|[cd]e)*(a|b)", "(a*)(b*)(a|ab)*", "[a-z]*(ab|a)*")

  "Prog.loopTable" should "be stable across calls and agree with a fresh computation" in {
    for (re <- loopHeavy ++ Seq("[a-z]*", "abc", "(foo|bar|baz|qux)")) {
      val p = prog(re)
      val (ids1, n1) = p.loopTable
      val (ids2, n2) = p.loopTable
      val (fresh, freshN) = freshLoopTable(p)

      withClue(s"/$re/: ") {
        n1 shouldBe freshN
        n2 shouldBe freshN
        ids1.toSeq shouldBe fresh.toSeq
        ids2.toSeq shouldBe fresh.toSeq
        // the same array instance every time: no rebuild per match
        (ids1 eq ids2) shouldBe true
      }
    }
  }

  it should "report the loop count that the number of LOOP instructions implies" in {
    for (re <- loopHeavy) {
      val p = prog(re)
      val (ids, n) = p.loopTable
      val loops = (0 until p.numInst).count(i => p.getInst(i).op == InstOp.LOOP)
      withClue(s"/$re/: ") {
        n shouldBe loops
        loops should be > 0
        // every LOOP instruction gets a dense id in [0, n) and no other pc does
        (0 until p.numInst).foreach { i =>
          if (p.getInst(i).op == InstOp.LOOP) ids(i) should (be >= 0 and be < n)
          else ids(i) shouldBe 0
        }
        (0 until n).toSet shouldBe (0 until p.numInst).filter(i => p.getInst(i).op == InstOp.LOOP).map(ids(_)).toSet
      }
    }
  }

  it should "not be mutated by a match" in {
    val p = prog("(a|aa)*b")
    val (before, n) = p.loopTable
    val snapshot = before.toSeq
    BacktrackVM.matches(p, "aab")
    BacktrackVM.matches(p, "aaab")
    BacktrackVM.matches(p, "bbbb")
    p.loopTable._2 shouldBe n
    p.loopTable._1.toSeq shouldBe snapshot
  }

  "BacktrackVM with the cached table" should "still agree with CPS on a small table" in {
    val alphabet = "ab"
    val inputs = allStrings(alphabet, 5)
    for (re <- loopHeavy) {
      val pr = Pattern.compile(re)
      val p = prog(re)
      for (in <- inputs) {
        val vm = BacktrackVM.matches(p, in)
        val cps = CPSMatcher.matches(pr.pattern, pr.groupCount, in)
        withClue(s"/$re/ on '$in': ") { vm shouldBe cps }
      }
    }
  }
}
