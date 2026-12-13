/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import parsley.quick.*
import parsley.expr.*
import parsley.Parsley.pure
import parsley.syntax.character.charLift
import parsley.errors.combinator.*
import parsley.syntax.all.*

import cats.collections.{Diet, Range}

import scala.language.implicitConversions

import Regex.*

private object parsers {
    // FIXME: these sets are non-exhaustive right now
    private val keyChars = Set('(', ')', '{', '}', '[', '.', '*', '+', '?', '\\', '|', '$', '^')
    // private val escapableChars = keyChars ++ Set('<', '>', ',', '&')

    lazy val regex = expr <~ eof
    // technically, they can be empty on either side of this... we need an Epsilon
    private lazy val expr: Parsley[Regex] = chain.right1(term)(Alt from '|')
    private lazy val term = Cat(some(chain.postfix(atom)(postfixOps) <|> quoteRun))
    private lazy val atom = nonCapture | capture | lit | propEsc | (Dot from '.') | anchor | predefinedEsc | cls
    // zero-width anchors: `^` and `$` are in `keyChars`, so they can never be read as literals.
    // java's default (non-MULTILINE) meaning of these is LineStart/LineEnd; the `\b`-family
    // escapes are handled with the other predefined escapes, below.
    private lazy val anchor = (LineStart from '^') | (LineEnd from '$')
    private lazy val nonCapture = atomic(string("(?:")) ~> expr <~ ')' map NonCapture.apply
    private lazy val capture = '(' ~> expr <~ ')' map Capture.apply
    private lazy val lit = Lit(noneOf(keyChars).map(_.toInt) | charEsc)
    // I believe these two can always appear together, are ambiguous, and `charEsc` should always be first, so make it atomic
    private lazy val charEsc: Parsley[Int] = {
        // corresponds with \x{ ... }
        val hexArbEscX = hexDigit.foldLeft1[BigInt](0)((n, d) => n * 16 + d.asDigit)
                                 .collectMsg("characters cannot exceed largest codepoint 0x1ffff") {
                                     case n if n <= Character.MAX_CODE_POINT => n.toInt
                                 }
        // corresponds with \xhh
        val hexFixedEscX = (hexDigit, hexDigit).zipped((d1, d2) => d1.asDigit * 16 + d2.asDigit)
        // corresponds with \uHHHH
        val hexFixedEscU = (hexDigit, hexDigit, hexDigit, hexDigit).zipped((d1, d2, d3, d4) => d1.asDigit * 4096 + d2.asDigit * 256 + d3.asDigit * 16 + d4.asDigit)
        val hexCodeEscX = '{' ~> hexArbEscX <~ '}' | hexFixedEscX
        val octCode = range(min = 1, max = 3)(octDigit).mapFilterMsg { ds =>
            val n = ds.foldLeft(0)((n, d) => n * 8 + d.asDigit)
            if (n > 255) Left(Seq("octal escape sequences cannot be greater than 0377 (255 in decimal)"))
            else Right(n)
        }
        val numeric = 'x' ~> hexCodeEscX | '0' ~> octCode | 'u' ~> hexFixedEscU
        // `\cx`: the control character corresponding to x, i.e. `x ^ 0x40`. java takes any
        // character here, not just `@`-`_`: `\ca` is 0x21, `\c0` is 0x70, and `\c?` is 0x7f.
        // It only rejects a `\c` with nothing after it, which consuming an item already gives us.
        val control = 'c' ~> item.map(c => c.toInt ^ 0x40)
        val single = choice(
            't' as 0x00009,
            'n' as 0x0000a,
            'r' as 0x0000d,
            'f' as 0x0000c,
            'a' as 0x00007,
            'e' as 0x0001b,
            '.' as '.'.toInt,
        ) // probably a nicer way of escaping dot
        // java's rule: a backslash before a non-alphanumeric is that literal character, so
        // `\*` is `*`, `\]` is `]` (including inside a class), and `\-` is `-`. Before this
        // case existed only `\` and `\.` could escape a metacharacter, so `"\*".regex` and
        // `"[\]]".regex` failed to parse while java accepts both. Alphanumerics are excluded
        // on purpose: `\d`/`\w`/`\s`/`\b` are defined escapes and unknown ones (`\q`) are
        // an error in java, so they must not silently become literals.
        val punctuation = satisfy(c => !c.isLetterOrDigit).map(_.toInt)
        atomic('\\' ~> (single | numeric | control | punctuation))
    }
    /** The body of a `\Q...\E` quote: everything up to the two-character sequence `\E`, or the
      * end of the input if it is unterminated. Nothing inside is escaped -- java scans for a
      * literal `\E`, so `\Q\\E\E` quotes a single backslash and then trips over the stray `\E`.
      */
    private lazy val quotedChars: Parsley[List[Int]] =
        (many(noneOf('\\').map(_.toInt) <|> atomic('\\' ~> notFollowedBy('E')).as('\\'.toInt)))
            <~ option(atomic(string("\\E")))

    // `\d \D \s \S \w \W \h \H \v \V` are sets both at the top level (where they become a
    // `Class`) and inside `[...]` (where they feed the union/intersection algebra), so the sets
    // themselves live here and are shared. `\R` is a `Regex`, not a set, so it is top-level only
    // (java rejects `[\R]` too). NOTE: `\p{...}`/`\P{...}` are part of `setEsc` below, since java
    // allows them inside a class as well.
    private lazy val setEsc: Parsley[Diet[Int]] = atomic('\\' ~> (setEscaped | posix))

    private lazy val setEscaped: Parsley[Diet[Int]] = choice(
        'd' as Digit.set,
        'D' as (Regex.AllSet -- Digit.set),
        's' as Whitespace.set,
        'S' as (Regex.AllSet -- Whitespace.set),
        'w' as Word.set,
        'W' as (Regex.AllSet -- Word.set),
        'h' as HorizontalWhitespace.set,
        'H' as (Regex.AllSet -- HorizontalWhitespace.set),
        'v' as VerticalWhitespace.set,
        'V' as (Regex.AllSet -- VerticalWhitespace.set),
    )

    /** `\p{name}`/`\P{name}` over java's POSIX classes. These are the US-ASCII definitions java
      * gives when `UNICODE_CHARACTER_CLASS` is off, and -- like java -- the names are
      * case-sensitive and are not accepted without the braces.
      */
    private lazy val posix: Parsley[Diet[Int]] = {
        val lower = Diet.fromRange(Range('a'.toInt, 'z'.toInt))
        val upper = Diet.fromRange(Range('A'.toInt, 'Z'.toInt))
        val digit = Digit.set
        val alpha = lower | upper
        val alnum = alpha | digit
        // !"#$%&'()*+,-./:;<=>?@[\]^_`{|}~
        val punct = Diet.fromRange(Range('!'.toInt, '/'.toInt)) |
                    Diet.fromRange(Range(':'.toInt, '@'.toInt)) |
                    Diet.fromRange(Range('['.toInt, '`'.toInt)) |
                    Diet.fromRange(Range('{'.toInt, '~'.toInt))
        val graph = alnum | punct
        val names = List(
            "Lower"  -> lower,
            "Upper"  -> upper,
            "ASCII"  -> Diet.fromRange(Range(0x0000, 0x007f)),
            "Alpha"  -> alpha,
            "Digit"  -> digit,
            "Alnum"  -> alnum,
            "Punct"  -> punct,
            "Graph"  -> graph,
            "Print"  -> (graph | Diet.one(' '.toInt)),
            "Blank"  -> (Diet.one(' '.toInt) | Diet.one('\t'.toInt)),
            "Cntrl"  -> (Diet.fromRange(Range(0x0000, 0x001f)) | Diet.one(0x007f)),
            "XDigit" -> (digit | Diet.fromRange(Range('a'.toInt, 'f'.toInt)) |
                Diet.fromRange(Range('A'.toInt, 'F'.toInt))),
            "Space"  -> Whitespace.set,
        )
        val bodies = names.map { case (name, set) => atomic(string(name).as(set)) }
        val body = choice(bodies*)
        ('p'.as(false) <|> 'P'.as(true)).zip('{' ~> body <~ '}').map { case (negate, set) =>
            if (negate) Regex.AllSet -- set else set
        }
    }

    // `\p{...}`/`\P{...}` standing on its own, as a class
    private lazy val propEsc: Parsley[Regex] = atomic('\\' ~> posix).map(set => Class(set))

    /** `\Q...\E`: everything up to the `\E` is a literal character (see `quotedChars`), so no
      * metacharacter in the body has any meaning. java rejects a quantifier directly after an
      * empty `\Q\E` as a "dangling meta character", so we refuse to let one attach to nothing.
      */
    /** `\Q...\E`. java's lexer turns the quoted run into plain literal *characters*, so a
      * quantifier after it binds to the last character only: `\Qab\E?` is `ab?`, not
      * `(ab)?`. This is why the run is spliced into the term rather than being one atom --
      * as an atom, `?` would make the whole run optional and accept strings java rejects.
      * An empty `\Q\E` is the empty string, and a quantifier after it dangles, exactly as
      * in java.
      */
    private lazy val quoteRun: Parsley[Regex] = atomic('\\' ~> 'Q' ~> quotedChars).flatMap { cs =>
        cs match {
            case Nil => pure(Cat(Nil))
            case _ =>
                val init = cs.init.map(c => Lit(c): Regex)
                (pure(Lit(cs.last): Regex) <~> many(postfixOps))
                    .map { case (last, fs) => Cat(init :+ fs.foldLeft(last)((r, f) => f(r))) }
        }
    }

    lazy val cls = {
        lazy val clsSet: Parsley[Diet[Int]] = '[' ~> ('^' ~> clsBody.map(Regex.AllSet -- _) | clsBody) <~ ']'
        // classes may not be empty, and ] can be used as part of one in that instance: []] is ], but [a]] is a] and [] is an error
        // although []a] is also treated as `a|]`...
        lazy val clsBody = clsIntersect | ']' ~> clsIntersect
        lazy val clsAtom = noneOf(']', '[', '\\', '&').map(_.toInt) | atomic('&'.map(_.toInt) <~ notFollowedBy('&')) | charEsc
        lazy val clsRange = clsAtom.zip(option(atomic('-' ~> clsAtom))).mapFilterMsg {
            case (l, Some(r)) if l < r => Right(Diet.fromRange(Range(l, r)))
            case (l, Some(r))          => Left(Seq(s"ranges must be ascending, but '$l' is greater than '$r'")) // TODO: whitespace in message!
            case (l, None) => Right(Diet.one(l))
        } | setEsc | clsQuoted
        // `\Q...\E` quotes literally inside a class too, and java lets the LAST quoted character
        // begin a range: `[\Qa\E-z]` is `[a-z]`, whereas `[\Qa-z\E]` is just {a, '-', z} because
        // the '-' is quoted. An empty `\Q\E` contributes nothing and does not eat a following '-'.
        lazy val clsQuoted: Parsley[Diet[Int]] =
            atomic('\\' ~> 'Q' ~> quotedChars).flatMap { cs =>
                val set = cs.foldLeft(Diet.empty[Int])((acc, c) => acc.add(c))
                val range = cs.lastOption.fold(empty) { last =>
                    atomic('-' ~> clsAtom).mapFilterMsg { r =>
                        if (last <= r) Right(Diet.fromRange(Range(last, r)))
                        else Left(Seq(s"ranges must be ascending, but '$last' is greater than '$r'"))
                    }
                }
                // an empty quote leaves java's class just as empty as it found it, so the `]` that
                // would have closed it stays a literal and the class is never closed: `[\Q\E]` is
                // an error rather than the empty class
                val body = option(range).map(_.fold(set)(set | _))
                if (cs.isEmpty) notFollowedBy(']') ~> body else body
            }
        lazy val clsUnion = (clsRange | clsSet).reduceLeft(_ | _)
        // intersection is lowest precedence, but it's a bit of a pain, because [&&X] and [X&&] are legal, but [&&] is not.
        // similarly, [X&&..&&Y] is the same as [X&&Y].
        lazy val clsIntersect = sepBy1(option(clsUnion), "&&").mapFilterMsg { css =>
            css.flatten.reduceOption(_ & _) match
                case Some(cs) => Right(cs)
                case None     => Left(Seq("class intersections cannot be empty on both sides"))
        }
        Class(clsSet)
    }
    // Counted repetitions are lowered by *expansion* (see PatternBuilder), so a huge count would
    // blow the heap rather than merely run slowly: cap them at parse time instead of accepting
    // them silently. (java.util.regex itself only rejects counts above Int.MaxValue, so this is
    // deliberately stricter -- see the U2 report.)
    private val maxRep = 65535
    private lazy val repCount: Parsley[Int] =
        digit.foldLeft1[BigInt](0)((n, d) => n * 10 + d.asDigit).mapFilterMsg { n =>
            if (n > maxRep) Left(Seq(s"repetition count $n is greater than the maximum of $maxRep"))
            else Right(n.toInt)
        }
    // `{n}`, `{n,}`, `{n,m}`: greedy counted forms only (the lazy `{n,m}?` is not supported yet).
    // `{` is a key character, so it can never be a literal: once it is consumed a failure here is
    // committed (parsley does not backtrack over consumed input), which pins the error message on
    // the counted repetition instead of letting it slide into a later, confusing failure.
    private lazy val countedRep: Parsley[Regex => Regex] = (('{' ~> repCount).flatMap { n =>
        (option(',' ~> option(repCount)) <~ '}').mapFilterMsg {
            case None                   => Right((r: Regex) => Exactly(r, n))
            case Some(None)             => Right((r: Regex) => AtLeast(r, n))
            case Some(Some(m)) if m < n => Left(Seq(s"repetition range {$n,$m} is out of order: the minimum is greater than the maximum"))
            case Some(Some(m))          => Right((r: Regex) => Between(r, n, m))
        }
    })
    // `a*?`, `a+?`, `a??`, `a{2,3}?`: the trailing `?` makes the quantifier lazy. It is wrapped in
    // `Regex.Lazy` rather than folded into each quantifier, and `PatternBuilder` decides what
    // laziness means for each form (an exact count has none; every optional copy of `{n,m}?` is
    // lazy, not just the last). Reading it as the greedy `(a*)?` would be wrong, not merely
    // imprecise: it changes the language, since `a+?b` would then accept "b".
    private lazy val quantified: Parsley[Regex => Regex] = atomic(
        '*' #> Rep0.apply <|> '+' #> Rep1.apply <|> '?' #> Opt.apply <|> countedRep
    )
    lazy val postfixOps: Parsley[Regex => Regex] =
        atomic(quantified <~ '?').map(f => (r: Regex) => Lazy(f(r))) <|> quantified
    lazy val predefinedEsc: Parsley[Regex] = atomic('\\' ~> predefined)
    lazy val predefined: Parsley[Regex] = choice[Regex](
        // zero-width assertions (java: `\b`/`\B` are Bound, `\A` is Begin, `\z` is End, `\Z` is
        // the same node as a non-MULTILINE `$`). Inside a class they remain unsupported.
        (WordBoundary from 'b'),
        (NonWordBoundary from 'B'),
        (InputStart from 'A'),
        (InputEnd from 'z'),
        (InputEndSansFinal from 'Z'),
        'd' ~> Digit.singleton,
        'D' ~> NonDigit.singleton,
        's' ~> Whitespace.singleton,
        'S' ~> NonWhitespace.singleton,
        'w' ~> Word.singleton,
        'W' ~> NonWord.singleton,
        'h' ~> HorizontalWhitespace.singleton,
        'H' ~> NonHorizontalWhitespace.singleton,
        'v' ~> VerticalWhitespace.singleton,
        'V' ~> NonVerticalWhitespace.singleton,
        'R' ~> Linebreak.singleton
    )

    // need to make these atomic in general
    private given Conversion[String, Parsley[String]] = str => atomic(string(str))
}

private def parse(str: String) = parsers.regex.parse(str).toEither
