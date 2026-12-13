/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import oregano.Regex

/** Lazy loops are loops too.
  *
  * `Prog.loopTable` originally assigned ids only to `InstOp.LOOP`, so every `LOOP_LAZY` in a
  * program shared id 0. `BacktrackVM` uses one `loopEntry` slot per id to detect a body that
  * matched empty at the current position; with all lazy loops sharing slot 0, an inner lazy
  * loop at that position made the outer one take its exit instead of iterating.
  *
  * The witness is `(a*?b*?)*?b` on `"aaabbb"`: java, the Pike VM and the CPS matcher all accept
  * it, while the backtracker returned false. The fix is the table, not the guard.
  */
class LoopLazyTableTests extends AnyFlatSpec with Matchers {

  private def progOf(re: String): Prog = {
    val c = Pattern.compile(re)
    ProgramCompiler.compileRegexp(c.pattern, c.groupCount)
  }

  it should "give every lazy loop its own entry slot" in {
    val prog = progOf("(a*?b*?)*?b")
    val (ids, n) = prog.loopTable
    val loopPcs = (0 until prog.numInst).filter { pc =>
      val op = prog.getInst(pc).op
      op == InstOp.LOOP || op == InstOp.LOOP_LAZY
    }
    n shouldBe 3
    loopPcs.size shouldBe 3
    loopPcs.map(ids).distinct.size shouldBe 3
  }

  it should "full-match a nested lazy loop that shares no entry slot" in {
    val prog = progOf("(a*?b*?)*?b")
    withClue("Pike VM: ") { RE2Machine(prog).matches("aaabbb") shouldBe true }
    withClue("backtracker: ") { BacktrackVM.matches(prog, "aaabbb") shouldBe true }
    withClue("public runtime engine: ") {
      Regex.runtimeEngine("(a*?b*?)*?b").matches("aaabbb") shouldBe true
    }
    Regex.runtimeEngine("(a*?b*?)*?b").findPrefixOf("aaabbb") shouldBe Some("aaab")
  }

  it should "match lazy loops under anchors, where the Pike VM cannot lower" in {
    List(
      ("^a*?b$", "aaab"),
      ("^a*?$", "aaa"),
      ("^(a*?)*?b$", "ab"),
      ("^(a*?)*?b$", "aaab"),
      ("^(a*?|b)*?b$", "aab"),
      ("^(a*?|b)*?b$", "ab"),
      ("^(a*?|b)*?b$", "aa"),
      ("^(a*?b??|ab)*?c$", "aabc"),
      ("^(a*?|ab)*?bc$", "abc"),
      ("^(a*|b)*b$", "aab"),
      ("^(a*|b)*b$", "aa"),
      ("^(a*?b*?)*?$", "aaabbb")
    ).foreach { case (re, in) =>
      val prog = progOf(re)
      withClue(s"backtracker /$re/ on '$in': ") {
        BacktrackVM.matches(prog, in) shouldBe java.util.regex.Pattern.compile(re).matcher(in).matches()
      }
      withClue(s"runtime engine /$re/ on '$in': ") {
        Regex.runtimeEngine(re).matches(in) shouldBe java.util.regex.Pattern.compile(re).matcher(in).matches()
      }
    }
  }

  it should "evaluate zero-width assertions inside the Pike VM" in {
    List(
      ("^a", "a"),
      ("a$", "a"),
      ("\\Aabc\\z", "abc"),
      ("\\bcat\\b", "cat"),
      ("\\Bcat", "cat"),
      ("^(a*?)*?b$", "ab"),
      ("^(a*?|b)*?b$", "aab"),
      ("^(a*?|b)*?b$", "ab"),
      ("^(a*?b*?)*?$", "aaabbb")
    ).foreach { case (re, in) =>
      val pr = Pattern.compile(re)
      val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
      withClue(s"Pike VM /$re/ on '$in': ") {
        (prog.hasEmptyWidth, RE2Machine(prog).matches(in)) shouldBe
          ((true, java.util.regex.Pattern.compile(re).matcher(in).matches()))
      }
    }
  }

  it should "find with zero-width assertions in the Pike VM" in {
    List(
      ("\\bcat\\b", "a cat!"),
      ("\\Aabc", "xxabc")
    ).foreach { case (re, in) =>
      val pr = Pattern.compile(re)
      val prog = ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
      val jm = java.util.regex.Pattern.compile(re).matcher(in)
      withClue(s"Pike VM find /$re/ on '$in': ") {
        RE2Machine(prog).find(in) shouldBe jm.find()
      }
    }
  }

  it should "find from an absolute offset without losing assertion context" in {
    val ap = Pattern.compile("^abc")
    val anchored = ProgramCompiler.compileRegexp(ap.pattern, ap.groupCount)
    val machine = RE2Machine(anchored)
    machine.find("abc", 0) shouldBe true
    machine.find("abc", 1) shouldBe false
    CPSMatcher.re2FindCaps(anchored, "abc", 1) shouldBe Some(None)

    val wp = Pattern.compile("\\bcat\\b")
    val word = ProgramCompiler.compileRegexp(wp.pattern, wp.groupCount)
    val wm = RE2Machine(word)
    wm.find("a cat", 2) shouldBe true
    wm.submatches.take(2).toList shouldBe List(2, 5)
    CPSMatcher.re2FindCaps(word, "a cat", 2) match {
      case Some(Some(caps)) => caps.take(2).toList shouldBe List(2, 5)
      case other            => fail(s"unexpected re2FindCaps result: $other")
    }
  }

  it should "use the Pike prefix matcher for assertion programs" in {
    val pp = Pattern.compile("^a*?b")
    val prefix = ProgramCompiler.compileRegexp(pp.pattern, pp.groupCount)
    val pm = RE2Machine(prefix)
    pm.matchesPrefix("aaab") shouldBe true
    pm.matchesPrefix("baaab") shouldBe true
    CPSMatcher.findPrefix(pp.pattern, pp.groupCount, "aaab") shouldBe true
    CPSMatcher.findPrefix(pp.pattern, pp.groupCount, "baaab") shouldBe true

    val cp = Pattern.compile("^a*?c")
    val cprefix = ProgramCompiler.compileRegexp(cp.pattern, cp.groupCount)
    val cm = RE2Machine(cprefix)
    cm.matchesPrefix("aaab") shouldBe false
    cm.matchesPrefix("baaab") shouldBe false
    CPSMatcher.findPrefix(cp.pattern, cp.groupCount, "aaab") shouldBe false
    CPSMatcher.findPrefix(cp.pattern, cp.groupCount, "baaab") shouldBe false
  }

  it should "hand assertion captures to the Pike VM on the CPS budget path" in {
    List(
      ("^(a*?b*?)*?$", "aaabbb"),
      ("^(a*?|b)*?b$", "aab")
    ).foreach { case (re, in) =>
      val pr = Pattern.compile(re)
      val jm = java.util.regex.Pattern.compile(re).matcher(in)
      withClue(s"CPS /$re/ on '$in': ") {
        CPSMatcher.matches(pr.pattern, pr.groupCount, in) shouldBe jm.matches()
      }
      withClue(s"forced CPS budget handoff /$re/ on '$in': ") {
        val caps = CPSMatcher.matchesWithCapsBudget(pr.pattern, pr.groupCount, in, 1L)
        caps should not be empty
        (caps.get(0), caps.get(1)) shouldBe ((0, in.length))
      }
    }
  }

  it should "flag greedy loops with nullable bodies for Java-priority fallbacks" in {
    def prog(re: String): Prog = {
        val p = Pattern.compile(re)
        ProgramCompiler.compileRegexp(p.pattern, p.groupCount)
    }
    prog("(a*?)*").hasGuardedGreedyLoop shouldBe true
    prog("(a|b*?)*").hasGuardedGreedyLoop shouldBe true
    prog("(a?)*").hasGuardedGreedyLoop shouldBe true
    prog("(a*?)*?").hasGuardedGreedyLoop shouldBe false
    prog("(a*?b*?)*?").hasGuardedGreedyLoop shouldBe false
    prog("(a*b)*").hasGuardedGreedyLoop shouldBe false
  }

  it should "use Java's line terminators for dot and reject EOF as a rune" in {
    val dotPattern = Pattern.compile(".")
    val dotProg = ProgramCompiler.compileRegexp(dotPattern.pattern, dotPattern.groupCount)
    dotProg.insts.exists(_.op == InstOp.RUNE_ANY_NOT_NL) shouldBe true
    val explicit = Pattern.compile("[^\\n]")
    val explicitProg = ProgramCompiler.compileRegexp(explicit.pattern, explicit.groupCount)
    explicitProg.insts.exists(_.op == InstOp.RUNE_ANY_NOT_NL) shouldBe false

    val dot = Regex.runtimeEngine(".")
    dot.matches("a") shouldBe true
    for (c <- List('\n', '\r', 0x85.toChar, 0x2028.toChar, 0x2029.toChar)) {
      dot.matches(c.toString) shouldBe false
    }
    val trailing = Regex.runtimeEngine("a.")
    trailing.matches("a") shouldBe false
    trailing.findFirstIn("a") shouldBe None
    trailing.findPrefixOf("a") shouldBe None
  }

  it should "keep nested lazy loops in the safety analysis" in {
    val prog = progOf("(a*?b*?)*?b")
    val lazyPcs = (0 until prog.numInst).filter(prog.getInst(_).op == InstOp.LOOP_LAZY)
    ProgAnalysis.loopSafety(prog).map(_.pc).filter(lazyPcs.contains) should have size 3
    ProgAnalysis.assertSafe(prog)
  }
}
