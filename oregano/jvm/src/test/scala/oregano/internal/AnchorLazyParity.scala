/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import oregano.Regex

/** Java parity for lazy loops mixed with zero-width assertions.
  *
  * Runtime calls use `Regex.runtimeEngine`, not the JDK-backed `Regex.runtime`. Inputs include
  * newlines so `$`, `\Z` and `\z` are exercised around Java's final-terminator rule. Capture
  * comparison is group 0 only: groups inside repetitions remain scoped out (verification §9.12).
  */
class AnchorLazyParity extends AnyFlatSpec with Matchers {
    private val bases = List(
        "a*?", "a+?", "a??", "(a|b)*?", "(a*?b*?)*?", "(a*?|b)*?",
        "(a*b)*?", "(a|b)*?b", "(a*?|b)*?b", "(a*b*?)*?b"
    )

    private val patterns: List[String] = {
        val generated = bases.flatMap { b =>
            val g = s"(?:$b)"
            List(s"^$g$$", s"^${g}b$$", s"^$g", s"$g$$", s"\\A$g\\z", s"\\b$g\\b", s"\\B$g\\B")
        }
        (generated ++ List(
            "^(a*?|b)*?b$", "^(a*|b)*b$", "^(a*?b??|ab)*?c$", "^(a*?|ab)*?bc$",
            "^(a*?b*?)*?$", "^(a*?)*?b$", "\\A(a*?b*?)*?b\\z", "\\A(a*?|b)*?b\\z",
            "\\b(a*?b*?)*?b\\b", "\\B(a*?|b)*?b\\B", "^(?:a*?|b)*?$", "^(?:a*b)*?b$",
            // Ergo-suggested shapes: dot, class atoms, bounded lazy repetitions.
            "^.*?$", "\\A.+?\\z", "\\A.*?\\Z", "^a+?\\b", "\\B.*?$", "^\\w+?\\b",
            "\\A\\d{1,3}?\\z", "\\B[a-z]+?\\B", "^\\s*?.*?$", "\\A(?:ab)+?\\z",
            "\\A(?:ab){2,5}?\\Z", "^.*?end\\z", "^.+?\\Z", "\\B\\d+?\\b",
            // Greedy loops with a nullable lazy/alternative body: Pike queue-order edges.
            "(a*?)*", "(a*?)*?", "(a*?)+", "(a*?)+?", "(a*?){1,3}", "(a*?){1,3}?",
            "(|a)*", "(a|)*", "(a*?|b)*", "(a|b*?)*", "(a*?b*?)*", "(a*?b*?)*?",
            "^(a*?)*$", "^(a*?)*?b$", "^(a*?)*b$",
            // Dot and Java's full line-terminator set, plus EOF-consuming shapes.
            ".", ".*", ".*?", "a.", "a.*", "a[^x]", "a[\\s\\S]", "^.*$", "^.*?$",
            "\\A.*?\\Z", "^.+?\\z", "(.?)*", "(.?)*?"
        )).distinct
    }

    private val alphabet = Vector('a', 'b', '\n')
    private val inputs: Vector[String] = (0 to 6).flatMap { n =>
        def words(k: Int, prefix: String): Vector[String] =
            if (k == 0) Vector(prefix)
            else alphabet.flatMap(c => words(k - 1, prefix + c))
        words(n, "")
    }.toVector ++ Vector("\r\n", "a\r\n", "aa\r\n", "\r", "\u0085", "\u2028", "\u2029",
        "a\r", "a\u0085", "a\u2028", "a\u2029")

    private def javaGroup0(m: java.util.regex.Matcher): Option[(Int, Int)] =
        if (m.find()) Some((m.start, m.end)) else None

    it should "agree with java on lazy loops mixed with assertions" in {
        var comparisons = 0
        var findComparisons = 0
        var prefixComparisons = 0
        var captureComparisons = 0
        var accepted = 0

        for (re <- patterns) {
            // runtimeEngine parses lazily, so force the Oregano parse inside the Try.
            val rt = scala.util.Try {
                val r = Regex.runtimeEngine(re)
                r.matches("")
                r
            }
            val jp = scala.util.Try(java.util.regex.Pattern.compile(re))
            (rt, jp) match {
                case (scala.util.Success(_), scala.util.Success(_)) => accepted += 1
                case _ => // keep the two parsers' supported sets scoped to shared syntax
            }
            if (rt.isSuccess && jp.isSuccess) {
                val r = rt.get
                val p = jp.get
                for (in <- inputs) {
                    val label = s"/$re/ on '$in'"
                    val jm = p.matcher(in)

                    val expectedMatch = jm.matches()
                    withClue(s"matches $label: ") {
                        r.matches(in).shouldBe(expectedMatch)
                    }
                    comparisons += 1

                    val expectedCaps = if (expectedMatch) Some((0, in.length)) else None
                    withClue(s"matchesWithCaps $label: ") {
                        r.matchesWithCaps(in).map(c => (c(0), c(1))).shouldBe(expectedCaps)
                    }
                    captureComparisons += 1

                    jm.reset()
                    val expectedFind = javaGroup0(jm).map { case (s, e) => in.substring(s, e) }
                    withClue(s"findFirstIn $label: ") {
                        r.findFirstIn(in).shouldBe(expectedFind)
                    }
                    findComparisons += 1

                    jm.reset()
                    val expectedPrefix = if (jm.lookingAt()) Some(in.substring(jm.start, jm.end)) else None
                    withClue(s"findPrefixOf $label: ") {
                        r.findPrefixOf(in).shouldBe(expectedPrefix)
                    }
                    prefixComparisons += 1
                }
            }
        }
        info(s"$accepted lazy/assertion patterns: $comparisons matches, $captureComparisons capture, " +
            s"$findComparisons find and $prefixComparisons prefix comparisons")
    }
}
