/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers.*

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}
import java.util.regex.Pattern as JPattern
import scala.util.{Failure, Success, Try}

/** The construct matrix and the bucketing logic, kept out of the suite so the
  * data can be rendered (docs/java-parity.md) as well as asserted on.
  *
  * The oracle is `java.util.regex` on the running JDK: for every pattern both
  * engines are asked to parse it, and where both accept, `BacktrackVM.matches`
  * is compared with `Matcher.matches()` on a handful of inputs. Oregano matches
  * from the start of the input, so full-match against full-match is the
  * like-for-like comparison.
  */
private object JavaParityMatrixTests {

    enum Verdict {
        // every pattern parsed by both engines and every input agreed
        case Agrees

        // Oregano parses, but at least one input disagrees with java
        case Diverges

        // Oregano rejects a pattern that java accepts (a syntax gap)
        case Unsupported

        // Oregano accepts a pattern that java rejects
        case OursOnly

        // both engines reject the pattern: no parity claim either way
        case BothReject
    }
    import Verdict.*

    final case class Case(pattern: String, inputs: Seq[String])
    final case class Family(name: String, cases: Seq[Case])

    final case class CaseResult(
        pattern: String,
        ours: String, // "ok" or the rejection message
        java: String, // "ok" or the rejection message
        agreed: Int,
        compared: Int,
        firstDivergence: Option[String],
        verdict: Verdict
    )

    final case class FamilyReport(
        family: String,
        cases: Seq[CaseResult],
        agreed: Int,
        compared: Int,
        verdict: Verdict
    ) {
        def firstDivergence: Option[String] = cases.flatMap(_.firstDivergence).headOption
    }

    private def msg(t: Throwable): String =
        Option(t.getMessage).getOrElse(t.getClass.getName)

    def evalCase(c: Case): CaseResult = {
        val ours = Try(Pattern.compile(c.pattern))
        val java = Try(JPattern.compile(c.pattern))

        ours match {
            case Failure(oe) =>
                java match {
                    case Failure(_) =>
                        CaseResult(c.pattern, s"rejected: ${msg(oe)}", "rejected", 0, 0, None, BothReject)
                    case Success(_) =>
                        CaseResult(c.pattern, s"rejected: ${msg(oe)}", "ok", 0, 0, None, Unsupported)
                }

            case Success(pr) =>
                java match {
                    case Failure(je) =>
                        CaseResult(c.pattern, "ok", s"rejected: ${msg(je)}", 0, 0, None, OursOnly)

                    case Success(jp) =>
                        Try(ProgramCompiler.compileRegexp(pr.pattern, pr.groupCount)) match {
                            // parsed but not compilable: a bug, not a syntax gap
                            case Failure(pe) =>
                                CaseResult(c.pattern, "ok", "ok", 0, 0,
                                    Some(s"prog compile failed: ${msg(pe)}"), Diverges)

                            case Success(prog) =>
                                val checks = c.inputs.map { in =>
                                    val o = Try(BacktrackVM.matches(prog, in))
                                    val j = Try(jp.matcher(in).matches())
                                    (in, o, j)
                                }
                                val agreed = checks.count { case (_, o, j) => o == j }
                                val first = checks.collectFirst {
                                    case (in, o, j) if o != j =>
                                        s"input ${quote(in)}: oregano=${show(o)} java=${show(j)}"
                                }
                                val verdict =
                                    if (agreed == checks.length) Agrees else Diverges
                                CaseResult(c.pattern, "ok", "ok", agreed, checks.length, first, verdict)
                        }
                }
        }
    }

    def evaluate(f: Family): FamilyReport = {
        val cases = f.cases.map(evalCase)
        val verdicts = cases.map(_.verdict)
        // worst-news-first: a family is as good as its weakest pattern
        val verdict =
            if (verdicts.contains(OursOnly)) OursOnly
            else if (verdicts.contains(Diverges)) Diverges
            else if (verdicts.contains(Unsupported)) Unsupported
            else if (verdicts.contains(Agrees)) Agrees
            else BothReject
        FamilyReport(f.name, cases, cases.map(_.agreed).sum, cases.map(_.compared).sum, verdict)
    }

    private def quote(s: String): String =
        "\"" + s.flatMap {
            case '\n' => "\\n"
            case '\r' => "\\r"
            case '\t' => "\\t"
            case '\u000B' => "\\u000B"
            case '\u2028' => "\\u2028"
            case ch => ch.toString
        } + "\""

    private def show(r: Try[Boolean]): String = r match {
        case Success(b) => b.toString
        case Failure(e) => s"threw ${msg(e)}"
    }

    /** One entry per construct family: 1-3 concrete patterns, a handful of inputs. */
    val families: Seq[Family] = Seq(
        Family("literal concat", Seq(
            Case("abc", Seq("", "abc", "abcd", "ab", "xabc")),
            Case("hello", Seq("hello", "Hello", "hell"))
        )),
        Family("alternation", Seq(
            Case("a|b", Seq("", "a", "b", "ab", "c")),
            Case("cat|dog", Seq("cat", "dog", "cow", "catdog"))
        )),
        Family("star *", Seq(
            Case("a*b", Seq("", "b", "ab", "aaab", "a", "ba")),
            Case("(ab)*", Seq("", "ab", "abab", "aba"))
        )),
        Family("plus +", Seq(
            Case("a+b", Seq("", "b", "ab", "aab", "a")),
            Case("(ab)+", Seq("ab", "abab", "", "aba"))
        )),
        Family("optional ?", Seq(
            Case("ab?", Seq("", "a", "ab", "abb")),
            Case("a?", Seq("", "a", "aa"))
        )),
        Family("exactly {n}", Seq(
            Case("ab{2}", Seq("a", "abb", "abbb", "ab")),
            Case("(ab){2}", Seq("abab", "ab", "ababab"))
        )),
        Family("at least {n,}", Seq(
            Case("ab{2,}", Seq("ab", "abb", "abbbb")),
            Case("a{2,}", Seq("a", "aa", "aaa"))
        )),
        Family("between {n,m}", Seq(
            Case("ab{2,3}", Seq("ab", "abb", "abbb", "abbbb")),
            Case("a{1,2}", Seq("", "a", "aa", "aaa"))
        )),
        Family("lazy *?", Seq(
            Case("a*?b", Seq("b", "ab", "aaab", "a")),
            Case("<.*?>", Seq("<>", "<a>", "<a><b>", "<a"))
        )),
        Family("lazy +?", Seq(
            Case("a+?b", Seq("b", "ab", "aab", "a")),
            Case("<.+?>", Seq("<a>", "<>", "<ab>"))
        )),
        Family("lazy ??", Seq(
            Case("ab??", Seq("a", "ab", "abb")),
            Case("a??b", Seq("b", "ab", "aab"))
        )),
        Family("capturing group", Seq(
            Case("(a)(b)c", Seq("abc", "acb", "ab", "abcc")),
            Case("(a+)(b+)", Seq("aab", "ba", "aabb"))
        )),
        Family("non-capturing group", Seq(
            Case("(?:ab)+c", Seq("abc", "ababc", "c", "ab")),
            Case("(?:a|b)+", Seq("ab", "c", ""))
        )),
        Family("nested groups", Seq(
            Case("((a)(b))+c", Seq("abc", "ababc", "c", "ab")),
            Case("((ab)+)c", Seq("abc", "ababc", "abcabc"))
        )),
        Family("dot .", Seq(
            Case(".", Seq("", "a", "ab", "\n", "\r", "\u2028")),
            Case("a.c", Seq("abc", "a\nc", "a\rc", "ac"))
        )),
        Family("class [abc]", Seq(
            Case("[abc]+", Seq("", "a", "cab", "d", "aXd")),
            Case("[abc]x", Seq("ax", "dx", "x"))
        )),
        Family("range [a-z]", Seq(
            Case("[a-z]+", Seq("", "abc", "ABC", "a1")),
            Case("[a-z0-9]+", Seq("a1", "A1", "abc"))
        )),
        Family("negated [^a]", Seq(
            Case("[^a]+", Seq("", "a", "b", "ab", "\n")),
            Case("[^abc]", Seq("a", "d", "b"))
        )),
        Family("set escape in class [\\d]", Seq(
            Case("[\\d]+", Seq("123", "a1", "", "12a")),
            Case("[\\w-]+", Seq("ab-1", "a b", "-"))
        )),
        Family("digit \\d", Seq(
            Case("\\d+", Seq("", "123", "a1", "1 2")),
            Case("\\d\\d", Seq("12", "1", "123"))
        )),
        Family("word \\w", Seq(
            Case("\\w+", Seq("", "ab_1", "a b", "--")),
            Case("\\w-\\w", Seq("a-b", "a b"))
        )),
        Family("space \\s", Seq(
            Case("\\s+", Seq("", " ", "\t\n", "a", "\u000B")),
            Case("a\\sb", Seq("a b", "a\tb", "ab"))
        )),
        Family("negated digit \\D", Seq(
            Case("\\D+", Seq("", "abc", "a1", "123")),
            Case("\\D\\d", Seq("a1", "1a"))
        )),
        Family("anchors ^abc$", Seq(
            Case("^abc$", Seq("abc", "xabc", "abc\n", "")),
            Case("^a.c$", Seq("abc", "abbc"))
        )),
        Family("word boundary \\babc\\b", Seq(
            Case("\\babc\\b", Seq("abc", "xabc", "abc x", "abcx"))
        )),
        Family("absolute \\Aabc\\z", Seq(
            Case("\\Aabc\\z", Seq("abc", "abc\n", "xabc"))
        )),
        Family("escapes", Seq(
            Case("a\\.b", Seq("a.b", "axb")),
            Case("a\\nb", Seq("a\nb", "ab")),
            Case("\\x41", Seq("A", "a")),
            Case("\\u0041", Seq("A", "a")),
            Case("\\012", Seq("\n", "a"))
        )),
        Family("flag group (?i)", Seq(
            Case("(?i)abc", Seq("abc", "ABC", "Abc")),
            Case("(?i)[a-z]+", Seq("abc", "ABC", "aBc"))
        )),
        Family("flag group (?s)", Seq(
            Case("(?s).", Seq("\n", "a", "\r")),
            Case("(?s)a.c", Seq("a\nc", "a\rc", "abc"))
        )),
        Family("named group (?<x>a)", Seq(
            Case("(?<x>a)", Seq("a", "b")),
            Case("(?<x>a)(?<y>b)", Seq("ab", "a"))
        )),
        Family("backreference (a)\\1", Seq(
            Case("(a)\\1", Seq("aa", "a", "aab")),
            Case("(ab)\\1", Seq("abab", "ab"))
        )),
        Family("lookahead a(?=b)", Seq(
            Case("a(?=b)", Seq("ab", "a", "ac")),
            Case("a(?=b)b", Seq("ab", "ac"))
        )),
        Family("negative lookahead a(?!b)", Seq(
            Case("a(?!b)", Seq("ac", "ab", "a")),
            Case("a(?!b)b", Seq("ab", "ac"))
        )),
        Family("lookbehind (?<=a)b", Seq(
            Case("(?<=a)b", Seq("ab", "b", "aab")),
            Case("(?<=ab)c", Seq("abc", "ac"))
        )),
        Family("possessive a*+", Seq(
            Case("a*+", Seq("aaa", "aaab", "")),
            Case("a++b", Seq("aaab", "ab", "aab")),
            // a real possessive must not give back: java rejects "a*+a" on "aaa"
            Case("a*+a", Seq("aaa", "aa", "a"))
        )),
        Family("atomic (?>a)", Seq(
            Case("(?>a)", Seq("a", "b", "aa")),
            Case("(?>a*)b", Seq("aab", "b", "ab"))
        )),
        Family("unicode property \\p{L}", Seq(
            Case("\\p{L}+", Seq("abc", "1", "aB")),
            Case("\\p{Lu}+", Seq("ABC", "abc"))
        )),
        Family("posix property \\p{Alpha}", Seq(
            Case("\\p{Alpha}+", Seq("abc", "1", "a1"))
        )),
        Family("quoted \\Qa.b\\E", Seq(
            Case("\\Qa.b\\E", Seq("a.b", "axb")),
            Case("\\Qa+\\E", Seq("a+", "aa"))
        ))
    )

    private def cell(s: String): String = s.replace("|", "\\|")

    def render(reports: Seq[FamilyReport], javaVersion: String, jdk: String): String = {
        val all = reports.flatMap(_.cases)
        def count(v: Verdict) = reports.count(_.verdict == v)

        val sb = new StringBuilder
        sb ++= "<!-- Generated by `oregano.internal.JavaParityMatrixTests`. Do not edit by hand. -->\n"
        sb ++= "\n# Java regex parity\n\n"
        sb ++= "Oregano's syntax and match semantics measured against `java.util.regex` as the oracle.\n"
        sb ++= s"Oracle: JDK $javaVersion ($jdk).\n\n"
        sb ++= "Generated from the construct matrix in\n"
        sb ++= "`oregano/jvm/src/test/scala/oregano/internal/JavaParityMatrixTests.scala`; regenerate with\n\n"
        sb ++= "```sh\n"
        sb ++= "OREGANO_PARITY_DOC=1 sbt -batch \"oregano/testOnly oregano.internal.JavaParityMatrixTests\"\n"
        sb ++= "```\n\n"
        sb ++= s"${all.length} patterns across ${reports.length} construct families. Every pattern is parsed by\n"
        sb ++= "`oregano.internal.Pattern.compile` and by `java.util.regex.Pattern.compile`; where both accept\n"
        sb ++= "it, `BacktrackVM.matches` is compared with `Matcher.matches()` on the family's inputs\n"
        sb ++= "(both are full-match, so the comparison is like for like).\n\n"
        sb ++= "Buckets, one per family (worst case wins when a family has several patterns):\n\n"
        sb ++= "- `agrees` — both engines parse every pattern and every input agrees\n"
        sb ++= "- `diverges` — Oregano parses, but an input disagrees with java\n"
        sb ++= "- `unsupported` — Oregano rejects a pattern java accepts (a syntax gap)\n"
        sb ++= "- `ours-only` — Oregano accepts a pattern java rejects\n\n"
        sb ++= "Every `diverges` / `ours-only` family must be listed in `knownDivergences` in the suite, so a\n"
        sb ++= "new one fails the build; `unsupported` families are expected today and only reported.\n\n"

        sb ++= "## Bucket totals\n\n"
        sb ++= "| bucket | families |\n|---|---|\n"
        for (v <- Seq(Agrees, Diverges, Unsupported, OursOnly)) sb ++= s"| ${v.toString} | ${count(v)} |\n"
        sb ++= s"| (both reject) | ${count(BothReject)} |\n\n"

        sb ++= "## Families\n\n"
        sb ++= "| family | pattern(s) | oregano | java | agreements | first divergence |\n"
        sb ++= "|---|---|---|---|---|---|\n"
        for (r <- reports) {
            val patterns = r.cases.map(c => s"`${cell(c.pattern)}`").mkString("<br>")
            val ours = r.cases.map(c => cell(c.ours)).mkString("<br>")
            val java = r.cases.map(c => cell(c.java)).mkString("<br>")
            val agree = r.cases.map(c => s"${c.agreed}/${c.compared}").mkString("<br>")
            val div = r.firstDivergence.map(cell).getOrElse("—")
            sb ++= s"| ${cell(r.family)} (${r.verdict}) | $patterns | $ours | $java | $agree | $div |\n"
        }

        val unsupported = all.filter(_.verdict == Unsupported)
        sb ++= "\n## Unsupported patterns\n\n"
        if (unsupported.isEmpty) sb ++= "None.\n"
        else {
            sb ++= "| pattern | oregano rejection message |\n|---|---|\n"
            for (c <- unsupported) sb ++= s"| `${cell(c.pattern)}` | ${cell(c.ours.stripPrefix("rejected: "))} |\n"
        }

        val diverging = all.filter(_.verdict == Diverges)
        sb ++= "\n## Divergences\n\n"
        if (diverging.isEmpty) sb ++= "None: every pattern both engines accept matches identically on the matrix inputs.\n"
        else {
            sb ++= "| pattern | first divergence |\n|---|---|\n"
            for (c <- diverging) sb ++= s"| `${cell(c.pattern)}` | ${cell(c.firstDivergence.getOrElse("?"))} |\n"
        }

        val oursOnly = all.filter(_.verdict == OursOnly)
        sb ++= "\n## Accepted by Oregano, rejected by java\n\n"
        if (oursOnly.isEmpty) sb ++= "None.\n"
        else {
            sb ++= "| pattern | java rejection message |\n|---|---|\n"
            for (c <- oursOnly) sb ++= s"| `${cell(c.pattern)}` | ${cell(c.java.stripPrefix("rejected: "))} |\n"
        }

        sb.result()
    }

    /** Walks up from the working directory to the sbt root, so the doc lands in
      * the repo even though sbt runs the test from a module directory.
      */
    def repoRoot: Path = {
        var p = Paths.get(sys.props.getOrElse("user.dir", ".")).toAbsolutePath.normalize
        while (p != null && !Files.exists(p.resolve("build.sbt"))) p = p.getParent
        if (p == null) Paths.get(sys.props.getOrElse("user.dir", ".")).toAbsolutePath else p
    }

    def writeDoc(content: String): Path = {
        val doc = repoRoot.resolve("docs").resolve("java-parity.md")
        Files.createDirectories(doc.getParent)
        Files.write(doc, content.getBytes(StandardCharsets.UTF_8))
        doc
    }
}

/** Differential test against `java.util.regex` (JDK's own engine) over a fixed
  * construct matrix. Lives in the JVM test tree only: `java.util.regex` does
  * not exist on Scala.js or Scala Native.
  */
class JavaParityMatrixTests extends AnyFlatSpec {
    import JavaParityMatrixTests.*
    import Verdict.*

    /** Families known to disagree with java today. Anything that starts to
      * disagree (or a new `ours-only` acceptance) fails the build, so this set
      * cannot rot: entries that stop diverging also fail.
      */
    private val knownDivergences: Set[String] = Set(
        // `Regex.Dot` is `AllSet -- '\n'`; java's dot also excludes \r, \u0085, \u2028, \u2029
        "dot .",
        // `a*+` parses as (a*)+ and gives back on backtracking: java's possessive does not
        "possessive a*+"
    )

    private lazy val reports: Seq[FamilyReport] = families.map(evaluate)

    for (r <- reports) {
        it should s"measure the '${r.family}' family" in {
            info(f"${r.family}%-34s ${r.verdict}%-12s ${r.agreed}/${r.compared}")
            for (c <- r.cases)
                info(s"    `${c.pattern}` ours=${c.ours} java=${c.java} ${c.agreed}/${c.compared}")

            if (r.verdict == Diverges || r.verdict == OursOnly) {
                assert(knownDivergences.contains(r.family),
                    s"family '${r.family}' is ${r.verdict} but is not in knownDivergences: ${r.firstDivergence}")
                ()
            }
        }
    }

    it should "keep knownDivergences honest (no stale entries)" in {
        val diverging = reports.filter(r => r.verdict == Diverges || r.verdict == OursOnly).map(_.family).toSet
        withClue("knownDivergences names families that no longer diverge: ") {
            diverging should contain allElementsOf knownDivergences
        }
    }

    it should "report bucket totals and every unsupported pattern" in {
        for (v <- Seq(Verdict.Agrees, Verdict.Diverges, Verdict.Unsupported, Verdict.OursOnly))
            info(f"${v.toString}%-12s ${reports.count(_.verdict == v)} families")
        reports.count(_.verdict == Verdict.BothReject) shouldBe 0
        for (r <- reports; c <- r.cases if c.verdict == Verdict.Unsupported)
            info(s"UNSUPPORTED ${r.family}: ${c.pattern} -> ${c.ours}")
        for (r <- reports; c <- r.cases if c.verdict == Verdict.Diverges)
            info(s"DIVERGES    ${r.family}: ${c.pattern} -> ${c.firstDivergence.getOrElse("?")}")
    }

    it should "write docs/java-parity.md when OREGANO_PARITY_DOC=1" in {
        if (sys.env.get("OREGANO_PARITY_DOC").contains("1")) {
            val doc = writeDoc(render(reports, sys.props("java.version"), sys.props("java.vm.vendor")))
            info(s"wrote $doc (${Files.size(doc)} bytes)")
            Files.size(doc) should be > 0L
        } else {
            info("OREGANO_PARITY_DOC not set: not writing docs/java-parity.md")
        }
    }
}
