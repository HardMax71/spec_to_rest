---
title: "What can a generator infer?"
description: "Rails, JHipster, Django REST framework, Smithy and OpenAPI offer different starting points for designing a library API."
---

Ann returns copy 7. Ben's reservation stays in place. The librarian scans the barcode
once. What request should the scanner send?

If we think of the desk as keeping a list of active loans, the return removes a loan.
`DELETE /loans/7` makes sense. If the desk keeps a record for each physical copy, the
return clears one field on that record. Now `PATCH /copies/7` looks reasonable too.

The [rule about Ben's reservation](/research/spec_language_design/worked-examples)
doesn't settle the choice. Both requests could leave the book on the shelf for Ben.
That gives us a practical question for a convention engine. How much of the interface
can we choose on the author's behalf, and when do we need to ask what a branch already
expects?

## Start with the record

In [Rails routing](https://guides.rubyonrails.org/routing.html#resource-routing-the-rails-default), declaring
`resources :loans` gives us routes for a collection and its members, including a way
to delete one loan. We can also add a [member route](https://guides.rubyonrails.org/routing.html#adding-member-routes)
for returning a particular copy. The developer first decides what the resource is.
After that, a lot of the spelling follows.

That division of work extends to storage. A Rails
[association](https://guides.rubyonrails.org/association_basics.html) lets us ask which loans belong to a reader. Whether
the database can reject a loan for an unknown reader depends on the constraints
we put on the tables. The distinction matters if a branch also imports loans from
a spreadsheet.

[JHipster](https://www.jhipster.tech/creating-an-entity/) takes the idea further. A developer can describe entities,
relationships and [field validations](https://www.jhipster.tech/jdl/entities-fields/) in JDL and generate a database
migration, a REST resource and tests for it. If the desk needs to keep a due date
on every loan, that's a good place to say so. Deciding whether Ben's reservation
prevents Ann from renewing calls for a rule that brings several facts together.

[Django REST framework](https://www.django-rest-framework.org/api-guide/viewsets/) gives the developer places to write such a rule.
A serializer can [validate fields together](https://www.django-rest-framework.org/api-guide/serializers/#object-level-validation).
A viewset can expose a return as an extra action and consult the current loan.
The question is whether a rule written once could guide
that action and also give a test a way to judge the result.

## Start with the request

Suppose the branches already have scanners. Every one sends
`POST /copies/7/return`. Replacing the database shouldn't mean replacing the scanners.

[Smithy](https://smithy.io/2.0/spec/http-bindings.html) lets us bind a named operation to that method and path.
Its [constraint traits](https://smithy.io/2.0/spec/constraint-traits.html) can restrict a copy number to positive values.
Its [behavior traits](https://smithy.io/2.0/spec/behavior-traits.html) can tell a client whether it's safe to retry
an operation with the same intended effect. For a return, we'd want to know what
happens if the first request succeeded but the reply never reached the desk.

[OpenAPI](https://spec.openapis.org/oas/v3.1.0.html#operation-object) puts an operation under a path and an HTTP method. We can
describe what the scanner sends and the replies it understands. A generator can
then give a team a starting point for the server. For example, the
[Spring generator](https://openapi-generator.tech/docs/generators/spring/) can produce just the API interfaces. That still
leaves the team to decide how a successful return affects Ben's hold.

If the public interface is already settled, the scanners give us a simple test.
Can we change the way the branch stores a loan and still accept the old requests?

## Start with the promise

Vowfox starts with the facts that must hold after a call. Ann no longer has the book.
Ben still has the hold. A loan on copy 8 survives untouched.

We can use those facts in two ways. They tell us what an implementation has to
preserve. The way the author writes them also gives us clues about a suitable
interface. Removing an entry suggests a deletion. Changing a field on an existing
record suggests an update. Those clues depend on how the author chose to represent
a loan.

We'd like an author to be able to review the resulting choices one at a time.
Keep the lookup route. Give the return the path the scanners already use. Change
the reservation policy without having to touch either.

## How would we know the defaults help?

Give two groups the same library policy and a set of requests from an existing branch.
Ask one group to describe every route and the other to review suggested routes.
Time how long it takes each group to get the scanners working. Then change just
the policy and repeat the exercise.

Count the mistakes that survive review as well as the edits people save. A default
that sends a return and a reservation to the same handler can cost more to find
than writing two paths by hand. To see how that can happen, start with
[the rules for choosing a method](/research/convention_engine/ruleset).
