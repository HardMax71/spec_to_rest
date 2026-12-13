---
title: "Type system"
description: "What a copy number, a hold and a waiting list tell us about the rules a type can express."
---

Ben is first in line for copy 7. Dee joins the waiting list. If the library stores
`{Ben, Dee}`, can it still tell who arrived first?

A set remembers both names and forgets their order. A sequence keeps the order but lets
Ben appear twice. Choosing a type settles some questions about the library's policy and
leaves others for the author to answer.

## A number isn't a library card

Start with the simpler library that takes one reservation per copy. It uses positive
numbers for both copies and readers.

```spec
type CopyId = Int where value > 0
type ReaderId = Int where value > 0
```

`where` narrows a type to the values that satisfy a condition. This is a *refinement*.
Inside the condition, `value` stands for the candidate number. A reader number can be
used in a calculation on integers. Going the other way, we need a reason to believe
the integer is positive.

Now suppose reader 42 leaves the library. Nothing happens to the number 42. Whether
it identifies a current member depends on the state of the library, so `Borrow` asks
for `reader in members` as well.

The two aliases also expose a design choice. They document which number goes where,
but they describe exactly the same set of integers. If we want a type checker to reject
a copy number in place of a reader number, we need a rule that treats their names
as distinct even when their values satisfy the same conditions.

## What a reservation needs to remember

```spec
state {
  copies: Set[CopyId]
  members: Set[ReaderId]
  loans: CopyId -> lone ReaderId
  holds: CopyId -> lone ReaderId
}
```

The word after the arrow sets the *multiplicity*. Read it from left to right, for
one source at a time.

| Declaration | For each source |
| --- | --- |
| `home: Copy -> one Branch` | Every copy has exactly one home branch. |
| `holds: CopyId -> lone ReaderId` | A copy has no hold or one hold. |
| `staff: Branch -> some Librarian` | Every branch has at least one librarian. |
| `interests: Reader -> set Subject` | A reader can follow any number of subjects, including none. |

`lone` lets Ben reserve several copies. To limit him to one, we'd have to look in the
opposite direction and count the copies held for Ben. There is also a difference between
"every copy has a branch" and "every recorded assignment has a branch." The first rule
requires us to know which copies exist, including the ones we might have forgotten to
assign.

For a waiting list, the order in which the library received the requests matters.
Here are four ways to represent related information.

| Type | Question it can answer |
| --- | --- |
| `Set[ReaderId]` | Who is waiting? |
| `Seq[ReaderId]` | Who is first, and who comes next? |
| `Map[CopyId, Seq[ReaderId]]` | What's the queue for each copy with an entry? |
| `Option[ReaderId]` | Is there a reader to notify, and if so, who? |

These four constructors take type arguments and can nest. Keeping the set of constructors
small lets us spell out what equality, membership and updates mean for each one.
An empty queue and an absent map entry can still be different values. The library has to
decide whether both mean "nobody is waiting."

An option makes absence explicit. `some(reader)` names a particular reader and `none`
means there isn't one. An update may need a third possibility, "leave this field alone."
If a client can both omit a field and clear it, the API needs a way to tell those requests
apart.

## When a loan needs its own fields

A pair of numbers stops being enough when the library wants to track renewals. One
possible extension gives each loan a due date and records when the copy came back.

```spec
enum LoanStatus { OPEN, RETURNED }

entity Loan {
  id: Int where value > 0
  copy: CopyId
  borrower: ReaderId
  due: DateTime
  status: LoanStatus
  returned_at: Option[DateTime]

  invariant: (status = RETURNED) iff (returned_at != none)
}
```

The enum limits the names a status can take. The invariant relates two fields of the
same loan. It rules out both a returned book with no return time and an open loan with
a return time. A rule about two open loans for the same copy would have to look beyond
a single record.

Sharing fields raises a separate question. `entity ReferenceCopy extends Copy` can express
what the two records have in common. If reference copies must stay in the building, we
still need to decide whether an operation that lends a `Copy` may accept a `ReferenceCopy`.
The question gets harder for a collection. If a method could write any copy into a set
of reference copies, the set would lose its guarantee. We'd want a rule for substitution
before allowing that conversion.

## Following a type through a rule

Suppose `copy` is a `CopyId` and `reader` is a `ReaderId`. Read the following expressions
against the original state with one hold per copy.

| Expression | Result | What we need to know |
| --- | --- | --- |
| `copy in loans` | `Bool` | Is this copy on loan? |
| `loans[copy]` | `ReaderId` | The copy must have a borrower. |
| `dom(loans)` | `Set[CopyId]` | Each occupied key occurs once. |
| `ran(loans)` | `Set[ReaderId]` | A reader with two books occurs once. |
| `#dom(loans) + 1` | `Int` | Counting gives a number, even for an empty set. |
| `pre(loans)`, `loans'` | `CopyId -> lone ReaderId` | A change of state preserves the declared type. |
| `if copy in loans then some(loans[copy]) else none` | `Option[ReaderId]` | Both branches describe the same kind of result. |

A predicate such as `reader in members` has a truth value. So does a quantified rule
about all borrowers. Combining them with `and` makes sense. Adding them to a loan count
would need an explicit way to turn truth into a number.

## What survives a round trip?

Imagine sending a loan to another branch and reading it back. The two branches have to
agree on more than the field names.

| Primitive | Library example | Question for the representation |
| --- | --- | --- |
| `String` | Title | Can the request and database preserve every character? |
| `Int` | Copy number | What's the largest number both systems can store exactly? |
| `Float` | Fraction of the collection on loan | When does rounding change a comparison? |
| `Bool` | Eligible for renewal | Is an omitted answer different from `false`? |
| `DateTime` | Due instant | Which time zone and precision describe the instant? |
| `Duration` | Renewal period | Are both branches counting the same unit? |
| `UUID` | Transfer identifier | Do two spellings identify the same transfer? |

The [solver's model](https://github.com/HardMax71/vowfox/blob/main/modules/verify/src/main/scala/vowfox/verify/z3/Declarations.scala)
makes some of these differences especially clear. Mathematical integers have no machine
limit. The real numbers used for `Float` have no floating-point rounding. A proof about
real arithmetic alone can't justify a conversion from a large integer to a floating-point
number. For a fine charged in cents we'd use an integer with explicit bounds.

The model represents a `DateTime` as seconds since the epoch and a `Duration` as a
number of seconds. Adding a renewal period to a due date makes sense. Adding two
due dates would be hard to explain even though the arithmetic works.

The solver treats UUIDs as opaque values we can compare for equality. A JSON string
carrying a UUID also needs a spelling the receiver can parse. Likewise, a restriction
on characters in a specification's string literals tells us nothing about the titles
a reader can submit.

A database can represent both a set and a sequence as a JSON array. To recover a set
we have to account for duplicates. To recover a queue we have to preserve positions.
A foreign key can establish that a named branch exists, but it can't by itself tell
us that every branch has staff. Even a default such as an empty list is a policy
choice if the alternative is "we haven't heard from this branch yet."

Types let us ask whether a single record or collection makes sense. To tell whether
returning a book left the right reader first in line, we need to
[compare two states](/research/spec_language_design/semantics).
