service Lending {
  enum Status { READY, HELD }
  entity Book {
    id: Int
    status: Status
  }
  entity Reader {
    id: Int
    active: Bool
  }
  state {
    books: Int -> lone Book
    readers: Int -> lone Reader
  }
  predicate permitted(flag: Bool) = flag = true

  transition Checkout {
    entity: Book
    field: status
    READY -> HELD via Reserve when permitted(approved) and readers[reader_id].active
  }

  operation Lookup {
    input: book_id: Int
    output: book: Book
    requires: book_id in books
    ensures:
      book = books[book_id]
      books' = books
      readers' = readers
  }

  operation Reserve {
    input: book_id: Int, reader_id: Int, approved: Bool
    output: book: Book
    requires:
      book_id in books
      reader_id in readers
    ensures:
      book = pre(books)[book_id] with { status = HELD }
      books' = pre(books) + {book_id -> book}
      readers' = readers
  }

  conventions {
    Reserve.http_path = "/books/{book_id}/reserve"
    Lookup.http_path = "/books/{book_id}"
  }
}
