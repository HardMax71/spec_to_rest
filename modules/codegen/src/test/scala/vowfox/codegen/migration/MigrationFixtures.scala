package vowfox.codegen.migration

import vowfox.ir.generated.VowfoxGenerated.*

private[migration] object MigrationFixtures:
  val posts: table_spec = TableSpec(
    "posts",
    "Post",
    List(
      ColumnSpec("id", "BIGSERIAL", false, None),
      ColumnSpec("author_id", "BIGINT", false, None),
      ColumnSpec("title", "VARCHAR(200)", false, None)
    ),
    "id",
    List(ForeignKeySpec("author_id", "users", "id", "CASCADE")),
    List("length(title) > 0"),
    List(IndexSpec("ix_posts_author", List("author_id"), false, None))
  )
