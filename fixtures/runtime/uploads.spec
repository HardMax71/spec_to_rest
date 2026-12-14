service Archive {
  entity Scan {
    title: String
    pages: Int
    file: String
    cover: Option[String]
    extras: Seq[String]
  }
  state { scans: Int -> lone Scan }

  operation CreateScan {
    input: title: String, pages: Int, file: String, cover: Option[String], extras: Seq[String]
    output: scan: Scan, id: Int
    ensures:
      id not in pre(scans)
      scan.title = title
      scan.pages = pages
      scan.file = file
      scan.cover = cover
      scan.extras = extras
      scans' = pre(scans) + {id -> scan}
  }

  conventions {
    CreateScan.upload "file" = "application/pdf"
    CreateScan.upload "cover" = "image/png"
    CreateScan.upload "extras" = "application/octet-stream"
  }
}
