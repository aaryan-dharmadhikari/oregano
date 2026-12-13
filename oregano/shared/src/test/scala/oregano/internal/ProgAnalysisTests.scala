/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers.*
import org.scalatestplus.scalacheck.ScalaCheckPropertyChecks
import org.scalacheck.Gen
import scala.util.Try

/** Tests for [[ProgAnalysis]]: the static Consumes / Guarded / Unreachable classification of
  * every `LOOP` in a compiled [[Prog]].
  *
  * The property test checks the analysis against an independent oracle — literal
  * nullability of the loop body taken from the `Pattern` AST that produced the Prog — rather
  * than against the analysis' own notion of "zero-width cycle". Java-free on purpose: it
  * belongs to `shared/src/test` so it can run on JVM, JS and Native.
  */
class ProgAnalysisTests extends AnyFlatSpec with ScalaCheckPropertyChecks {
    import ProgAnalysis.{LoopFinding, LoopKind}

    implicit override val generatorDrivenConfig: PropertyCheckConfiguration =
        PropertyCheckConfiguration(minSuccessful = 200)

    private val runeOps = Set("RUNE", "RUNE1", "RUNE_ANY", "RUNE_ANY_NOT_NL")

    // ---- helpers ----------------------------------------------------------------------

    private def compile(re: String): Prog = {
        val pr = Pattern.compile(re)
        ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)
    }

    private def compilePattern(pat: Pattern): Prog =
        ProgramCompiler.compileRegexp(pat, 4)

    private def loopPcs(prog: Prog): List[Int] =
        (0 until prog.numInst).toList.filter(pc => prog.getInst(pc).op == InstOp.LOOP)

    private def findings(re: String): List[LoopFinding] = ProgAnalysis.loopSafety(compile(re))

    private def kinds(re: String): List[LoopKind] = findings(re).map(_.kind)

    /** `p` can match the empty string. Read straight off the AST, never off the Prog. */
    private def nullable(pat: Pattern): Boolean = pat match {
        case Pattern.Lit(_)             => false
        case Pattern.Class(_)           => false // a class eats one character; an empty class eats none at all
        case Pattern.Cat(ps)            => ps.forall(nullable)
        case Pattern.Alt(left, right)   => nullable(left) || nullable(right)
        case Pattern.Rep0(_, _, _)         => true
        case Pattern.Capture(_, inner)  => nullable(inner)
        case Pattern.Emp(_)             => true // a zero-width assertion consumes nothing
    }

    /** Nullability of the body of every `Rep0` node, in AST order. One `Rep0` compiles to
      * exactly one `LOOP`, so this is the oracle multiset for the analysis' verdicts. */
    private def rep0BodyNullability(pat: Pattern): List[Boolean] = pat match {
        case Pattern.Lit(_) | Pattern.Class(_) => Nil
        case Pattern.Cat(ps)                   => ps.flatMap(rep0BodyNullability)
        case Pattern.Alt(left, right)          => rep0BodyNullability(left) ++ rep0BodyNullability(right)
        case Pattern.Rep0(inner, _, _)            => nullable(inner) :: rep0BodyNullability(inner)
        case Pattern.Capture(_, inner)         => rep0BodyNullability(inner)
        case Pattern.Emp(_)                    => Nil
    }

    private def assertCovered(re: String): List[LoopFinding] = {
        val prog = compile(re)
        val fs = ProgAnalysis.loopSafety(prog)
        withClue(s"pattern '$re' over ${prog.numInst} instructions:") {
            fs.map(_.pc) shouldBe loopPcs(prog)
            fs.count(_.kind == LoopKind.Unreachable) shouldBe 0
            ProgAnalysis.assertSafe(prog)
            // deterministic output
            ProgAnalysis.loopSafety(prog) shouldBe fs
        }
        fs
    }

    // ---- positive corpus --------------------------------------------------------------

    private val positiveCorpus = List("a*", "(ab)*", "(a|b)*", "a*b*c", "((a*)b)*c")

    behavior of "ProgAnalysis.loopSafety - consuming loops"

    it should "report one Consumes finding per LOOP and no dead loops for the positive corpus" in {
        for (re <- positiveCorpus) {
            val fs = assertCovered(re)
            withClue(s"pattern '$re': ${fs.map(_.describe).mkString("; ")}") {
                fs.map(_.kind) shouldBe List.fill(loopPcs(compile(re)).size)(LoopKind.Consumes)
                fs.foreach(_.cycle shouldBe Nil)
            }
        }
    }

    it should "prove every loop in the positive corpus consumes (assertSafe is a no-op)" in {
        positiveCorpus.foreach(re => ProgAnalysis.assertSafe(compile(re)))
    }

    // ---- nullable bodies: the runtime guard's territory -------------------------------

    private val nullableBodyRegexes = List("(a*)*", "(a*)+", "(a*b*)*", "((a)*)*", "(?:(a*))*")

    private val nullableBodyAsts = List(
        "rep0(rep0(a))"                       -> Pattern.rep0(Pattern.rep0(Pattern.lit('a'))),
        "rep0(Cat())"                         -> Pattern.rep0(Pattern.Cat(Nil)),
        "rep0(Alt(a, Cat()))"                 -> Pattern.rep0(Pattern.alt(Pattern.lit('a'), Pattern.Cat(Nil))),
        "rep0(Capture(rep0(a)))"              -> Pattern.rep0(Pattern.Capture(1, Pattern.rep0(Pattern.lit('a'))))
    )

    it should "classify a nullable loop body as Guarded, never Consumes" in {
        for (re <- nullableBodyRegexes) {
            val fs = assertCovered(re)
            val guarded = fs.filter(_.kind == LoopKind.Guarded)
            withClue(s"pattern '$re': ${fs.map(_.describe).mkString("; ")}") {
                guarded.size shouldBe 1
                // the flagged loop is the enclosing one: its head is allocated after its body
                guarded.head.pc shouldBe fs.map(_.pc).max
                val g = guarded.head
                g.cycle.head shouldBe g.pc
                g.cycle.last shouldBe g.pc
                g.cycle.size should be >= 2
                g.cycleOps.exists(runeOps.contains) shouldBe false
                g.cycleOps should have size g.cycle.size
            }
        }
    }

    it should "classify hand-built nullable bodies (()*, (a|)*, (a*)*) as Guarded" in {
        for ((label, pat) <- nullableBodyAsts) {
            val prog = compilePattern(pat)
            val fs = ProgAnalysis.loopSafety(prog)
            withClue(s"$label: ${prog.toString}\n${fs.map(_.describe).mkString("; ")}") {
                fs.map(_.pc) shouldBe loopPcs(prog)
                fs.count(_.kind == LoopKind.Guarded) shouldBe 1
                fs.count(_.kind == LoopKind.Consumes) shouldBe fs.size - 1
                ProgAnalysis.assertSafe(prog)
            }
        }
    }

    it should "not be fooled by a nullable sub-term inside a consuming body" in {
        // `(a+)*` is Rep0(Cat(a, Rep0(a))): a star inside the body does not make the BODY
        // nullable, because every iteration must still match its leading `a`.
        kinds("(a+)*") shouldBe List(LoopKind.Consumes, LoopKind.Consumes)
        kinds("(a*b)*") shouldBe List(LoopKind.Consumes, LoopKind.Consumes)
        kinds("(ba*)*") shouldBe List(LoopKind.Consumes, LoopKind.Consumes)
        // ... but a nullable body really is nullable, however deeply it is nested
        kinds("((a*)*)*").count(_ == LoopKind.Guarded) should be >= 1
    }

    it should "find the worked example of docs/termination.md for (a*)*" in {
        val prog = compile("(a*)*")
        (0 until prog.numInst).toList
            .map(pc => prog.getInst(pc).op.toString) shouldBe
            List("FAIL", "CAPTURE", "RUNE1", "LOOP", "CAPTURE", "LOOP", "MATCH")
        ProgAnalysis.loopSafety(prog).map(f => (f.pc, f.kind, f.cycle)) shouldBe List(
            (3, LoopKind.Consumes, Nil),
            (5, LoopKind.Guarded, List(5, 1, 3, 4, 5))
        )
        ProgAnalysis.loopSafety(prog).last.cycleOps shouldBe
            List("LOOP", "CAPTURE", "LOOP", "CAPTURE", "LOOP")
    }

    it should "agree with the runtime empty-iteration guard on exactly those loops" in {
        // The flagged loops are the ones the guard exists for: without it these would spin,
        // with it they terminate and match what java would match.
        BacktrackVM.matches(compile("(a*)*"), "aaa") shouldBe true
        BacktrackVM.matches(compile("(a+)*"), "aaa") shouldBe true
        BacktrackVM.matches(compile("(a*b*)*"), "aabb") shouldBe true
        BacktrackVM.matches(compile("((a)*)*"), "aaa") shouldBe true
        BacktrackVM.matches(compilePattern(Pattern.rep0(Pattern.Cat(Nil))), "") shouldBe true
    }

    // ---- unreachable ------------------------------------------------------------------

    it should "mark a loop that prog.start cannot reach as Unreachable, and refuse to call it safe" in {
        val b = new ProgBuilder()
        b.addInst(InstOp.FAIL)               // 0
        b.addInst(InstOp.MATCH)              // 1
        b.setStart(1)
        val loop = b.addInst(InstOp.LOOP)    // 2: dead zero-width self-loop
        b.getInst(loop).out = loop
        b.getInst(loop).arg = loop
        val prog = b.toProg

        ProgAnalysis.loopSafety(prog) shouldBe List(LoopFinding(loop, LoopKind.Unreachable, Nil, Nil))

        val ex = intercept[IllegalStateException](ProgAnalysis.assertSafe(prog))
        ex.getMessage should include(s"loop at pc $loop is unreachable")
    }

    // ---- property: analysis vs. nullable(AST) oracle ----------------------------------

    private val charG: Gen[Char] = Gen.oneOf('a', 'b', 'c')
    private val litG: Gen[String] = charG.map(_.toString)
    private val classG: Gen[String] =
        Gen.nonEmptyListOf(charG).map(cs => cs.distinct.sorted.mkString("[", "", "]"))

    private def atomG(d: Int): Gen[String] =
        if (d <= 0) Gen.oneOf(litG, classG)
        else Gen.frequency(
            3 -> litG,
            2 -> classG,
            2 -> regexG(d - 1).map(r => s"($r)"),
            1 -> regexG(d - 1).map(r => s"(?:$r)")
        )

    private def quantG(d: Int): Gen[String] =
        for { a <- atomG(d); q <- Gen.oneOf("", "", "", "*", "+") } yield a + q

    private def concatG(d: Int): Gen[String] =
        for { n <- Gen.choose(1, 3); ps <- Gen.listOfN(n, quantG(d)) } yield ps.mkString

    private def regexG(d: Int): Gen[String] =
        if (d <= 0) quantG(0)
        else Gen.frequency(
            3 -> concatG(d),
            1 -> (for { l <- concatG(d); r <- concatG(d) } yield s"$l|$r")
        )

    private val genRegex: Gen[String] = regexG(2).suchThat(s => s.nonEmpty && s.length <= 30)
    // bias towards nested stars so the Guarded branch is exercised, not just the easy case
    private val genNestedStar: Gen[String] = regexG(1).map(r => s"($r)*")
    private val genLoopRegex: Gen[String] = Gen.frequency(3 -> genRegex, 2 -> genNestedStar)

    it should "never call a nullable body Consumes, and report exactly one finding per LOOP (200 cases)" in {
        var guardedSeen = 0
        forAll(genLoopRegex) { re =>
            val built = Try {
                val pr = Pattern.compile(re)
                (pr.pattern, ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount))
            }
            whenever(built.isSuccess) {
                val (pat, prog) = built.get
                val fs = ProgAnalysis.loopSafety(prog)
                val expected = rep0BodyNullability(pat)
                guardedSeen += fs.count(_.kind == LoopKind.Guarded)
                withClue(s"pattern '$re' (${prog.numInst} instructions)\n$prog\n") {
                    // one finding per LOOP instruction, no more, no fewer, no dead loops
                    fs.map(_.pc) shouldBe loopPcs(prog)
                    fs.count(_.kind == LoopKind.Unreachable) shouldBe 0
                    // Guarded <=> the loop body can match empty, one-to-one with the AST
                    fs.map(_.kind == LoopKind.Guarded).sorted shouldBe expected.sorted
                    // and the one-directional statement the docs make, spelled out
                    fs.zip(fs.map(_.kind)).foreach { (f, k) =>
                        if (k == LoopKind.Consumes) f.cycle shouldBe Nil
                        else {
                            f.cycle.head shouldBe f.pc
                            f.cycleOps.exists(runeOps.contains) shouldBe false
                        }
                    }
                    ProgAnalysis.assertSafe(prog)
                }
            }
        }
        withClue("the generator must reach the Guarded case for this property to mean anything") {
            guardedSeen should be > 0
        }
    }

    // ---- cross-check against the corpora already in the suite -------------------------

    // every pattern literal used by StagedProgMatcherTests, the ChoiceBackoffsCollapseProbe
    // families (transcribed to regexes), plus the fuzz/capture suites' patterns
    private val existingSuitePatterns = List(
        "(ab)*bc|(def)",
        "(a|b)*c[0-9]",
        "[a-zA-Z0-9_.+-]*",
        "((ab)*|[cd]*)e(f|g)[0-9]",
        "((a|aa)*)b",
        "((a*)b*)bc",
        "((a*)b*)bc|(def)",
        "(((a)|b|cd)*)e",
        "(a|ab)*c",
        "(ab|a)*c",
        "(a|b)*c",
        "(a|aa)*b",
        "(a|bb)*c",
        "(ab|abc)*d",
        "(ab)*(a|ab)*c",
        "(a|ab)*(b*)c",
        "((a*)b)*c",
        "(a*)(a|ab)*c",
        "((ab)*|(a|ba)*)c",
        "((a|aa)*b*)*c",
        "(ab)*d(a|ab)*e",
        "(b*)*(ab)*c",
        "(a*)*b",
        "(b*)*bc",
        "(a*)(b*)c",
        "(a+)(b+)",
        "(.)*",
        "([0-9])*x",
        "((a)|(b))*",
        "(a(b)c)*",
        "(abc)*d",
        "(ab)+"
    )

    it should "cover every pattern already used by the staged-matcher suites" in {
        println(f"${"pattern"}%-28s ${"loops"}%5s  classification")
        for (re <- existingSuitePatterns) {
            val fs = assertCovered(re)
            val detail = fs
                .map(f => if (f.kind == LoopKind.Guarded) s"pc ${f.pc} Guarded" else s"pc ${f.pc} ${f.kind}")
                .mkString(", ")
            println(f"$re%-28s ${fs.size}%5d  $detail")
            // whatever the classification, a loop whose body is nullable must be Guarded
            val prog = compile(re)
            val pat = Pattern.compile(re).pattern
            fs.map(_.kind == LoopKind.Guarded).sorted shouldBe rep0BodyNullability(pat).sorted
            prog.numInst should be > 0
        }
        // the corpus does contain nullable bodies, so this cross-check is not vacuous
        existingSuitePatterns.exists(re => kinds(re).contains(LoopKind.Guarded)) shouldBe true
    }
}
