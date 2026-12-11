/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import parsley.quick.*
import parsley.expr.*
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
    private lazy val term = Cat(some(chain.postfix(atom)(postfixOps)))
    private lazy val atom = nonCapture | capture | lit | (Dot from '.') | anchor | predefinedEsc | cls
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
        // `\cx`: the control character corresponding to x (@-?) -- space is somehow valid for this, but don't know what to
        val control = 'c' ~> empty
        val single = choice(
            't' as 0x00009,
            'n' as 0x0000a,
            'r' as 0x0000d,
            'f' as 0x0000c,
            'a' as 0x00007,
            'e' as 0x0001b,
            '.' as '.'.toInt,
        ) // probably a nicer way of escaping dot
        atomic('\\' ~> (single | numeric | control | '\\'.map(_.toInt)))
    }
    private lazy val setEsc: Parsley[Diet[Int]] = empty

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
        } | setEsc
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
    }) <~ notFollowedBy('?') // `a{2,3}?` is lazy in java: reject it rather than mis-read it as `(a{2,3})?`, which accepts "a"
    lazy val postfixOps = '*' #> Rep0.apply <|> '+' #> Rep1.apply <|> '?' #> Opt.apply <|> countedRep
    lazy val predefinedEsc: Parsley[Regex] = atomic('\\' ~> predefined)
    lazy val predefined = choice(
        // zero-width assertions (java: `\b`/`\B` are Bound, `\A` is Begin, `\z` is End, `\Z` is
        // the same node as a non-MULTILINE `$`). These are the only escapes handled here that
        // are not character classes; inside a class `\b`-style escapes remain unsupported, as
        // before (classes only use `charEsc`).
        (WordBoundary from 'b'),
        (NonWordBoundary from 'B'),
        (InputStart from 'A'),
        (InputEnd from 'z'),
        (InputEndSansFinal from 'Z'),
        'd' as Class(Diet.fromRange(Range('0'.toInt, '9'.toInt))),
        'D' as Class(Regex.AllSet -- Diet.fromRange(Range('0'.toInt, '9'.toInt))),
        'w' as {
            val chars = Diet.fromRange(Range('a'.toInt, 'z'.toInt))
                      | Diet.fromRange(Range('A'.toInt, 'Z'.toInt))
                      | Diet.fromRange(Range('0'.toInt, '9'.toInt))
                      | Diet.one('_'.toInt)
            Class(chars)
        },
        'W' as {
            val chars = Diet.fromRange(Range('a'.toInt, 'z'.toInt))
                      | Diet.fromRange(Range('A'.toInt, 'Z'.toInt))
                      | Diet.fromRange(Range('0'.toInt, '9'.toInt))
                      | Diet.one('_'.toInt)
            Class(Regex.AllSet -- chars)
        },
        's' as Class(Diet.one(' '.toInt) | Diet.one('\t'.toInt) | Diet.one('\n'.toInt) | Diet.one('\u000B'.toInt) | Diet.one('\r'.toInt) | Diet.one('\f'.toInt)),
        'S'.as {
            val spaceSet = Diet.one(' '.toInt) | Diet.one('\t'.toInt) | Diet.one('\n'.toInt)
                         | Diet.one('\u000B'.toInt) | Diet.one('\r'.toInt) | Diet.one('\f'.toInt)
            Class(Regex.AllSet -- spaceSet)
        }
    )

    // need to make these atomic in general
    private given Conversion[String, Parsley[String]] = str => atomic(string(str))
}

private def parse(str: String) = parsers.regex.parse(str).toEither
