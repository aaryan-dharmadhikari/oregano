# Machine-checked core of the Backoffs theorems

Lean 4 model of `docs/backoffs-completeness.md`, covering the part of Theorem 1 that is
a statement about *positions* rather than characters.

```
lake build          # needs elan: curl https://elan-init.sh ... | sh
lake env lean Check.lean
```

`Check.lean` prints the axioms each theorem rests on. The results below depend on
`propext` and `Quot.sound` only; the two computational theorems depend on nothing at
all. There is no `sorry` anywhere in the project.

## What is modelled

`Backoffs.Basic` defines a loop body as a function from position to position: at each
position it either fails, or consumes a fixed `w` characters. That *is* Theorem 1's
hypothesis — fixed width is the constant `w`, unambiguity is the fact that the body is a
function, so there is exactly one way to match it at a position.

Two searches are defined over it:

- `cps` — the greedy CPS / recursive loop: take another iteration if you can, otherwise
  hand over to the continuation.
- `iter` — the position after `k` iterations, `none` if any of them fails. This is the
  only set of positions a single chain can ever reach, so it is the chain, without the
  list plumbing.

## What is proven

| theorem | statement |
|---|---|
| `Basic.cps_iff` | **Theorem 1, sufficiency.** The CPS loop succeeds within `n` iterations iff some `k ≤ n` lands on a position the continuation accepts. |
| `Basic.positions_are_progression` | The reachable positions are `start, start+w, start+2w, …` — "arithmetic alone", as the document puts it. |
| `Necessity.backoffs_misses` | On an ambiguous body (two widths at one position), the greedy chain misses the match. |
| `Necessity.cps_finds` | The CPS loop finds it by giving the first branch back. |
| `Necessity.fuel_cannot_help` | No amount of fuel fixes the chain: from `0` it only ever yields `[0,1]`. |
| `Necessity.backoffs_incomplete` | **Theorem 1, necessity.** There is a continuation a single-chain search cannot reach, so Backoffs is incomplete off the boundary. |

Necessity is a negative claim, and the document discharges it with witnesses (`(a|ab)*c`
on `"abc"`, `(b*)*bc` on `"bbc"`). The model does the same, with `(a|ab)*c`'s shape
(consume 1 or 2 at position 0, continuation accepts only at 2). What is *not* formalised
is a proof that *no* mechanism beats CPS (Theorem 2): that claim quantifies over "any
complete mechanism", which needs a cost model of matching that the document itself calls
an argument rather than a theorem.

## What is not modelled, and why

- **Characters.** The theorems quantify over positions; the character level is what the
  executable suites in `oregano/shared/src/test` check against `java.util.regex`.
- **The engines' bookkeeping** — frames, allocation, the instruction set. `Basic` is the
  semantics the engines are supposed to implement, not the engines.
- **Termination.** `cps` stops when the body fails; fuel only bounds the search, so no
  well-foundedness argument is needed or made.
- **Widths that vary between iterations.** That is exactly the ambiguous case, which is
  the counterexample rather than a theorem.
