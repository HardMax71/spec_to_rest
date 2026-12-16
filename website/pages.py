from pathlib import Path
from urllib.parse import urljoin

from mkdocs.plugins import event_priority
from mkdocs.structure.files import File

ROOT = Path(__file__).resolve().parents[1]
GUIDES = ("README.md", "docs/**/*.md", "editor/README.md", "proofs/ROOT")
SOURCES = ("examples/**/*", "benchmarks/agents/*.vow", "proofs/**/*", "modules/*/src/**/*")
SKILL = "skills/verify-business-rules/SKILL.md"
SITE_PAGES = {"index.md": "Home", "playground.md": "Playground"}
EXAMPLES = {
    "Refund approval": "refunds.vow",
    "Drawing revisions": "manufacturing.vow",
    "Warehouse packing": "packing/v2.vow",
    "Prior authorization": "startups/Authorization.vow",
}


class SkillFile(File):
    # The agent reads the original Markdown, including its YAML metadata.
    def is_documentation_page(self):
        return False


@event_priority(100)
def on_files(files, config):
    files.append(SkillFile(SKILL, str(ROOT), config.site_dir, config.use_directory_urls))
    for pattern in (*GUIDES, *SOURCES):
        for path in ROOT.glob(pattern):
            if not path.is_file() or path.is_symlink() or not path.resolve().is_relative_to(ROOT):
                continue
            if pattern in SOURCES and path.suffix not in {
                ".vow",
                ".lock",
                ".scala",
                ".mjs",
                ".thy",
                ".g4",
                ".expected",
            }:
                continue
            source = path.relative_to(ROOT).as_posix()
            destination = "get-started/index.html" if source == "README.md" else None
            files.append(
                File(
                    source,
                    str(ROOT),
                    config.site_dir,
                    config.use_directory_urls,
                    dest_uri=destination,
                )
            )


def on_page_markdown(markdown, page, config, files):
    if page.file.src_uri == "README.md":
        return markdown.replace("# Vowfox\n", "# Getting started\n", 1).replace(
            "https://hardmax71.github.io/vowfox/#", "index.md#"
        )


def on_nav(nav, config, files):
    sections = {"Start here": [(label, path) for path, label in SITE_PAGES.items()]}
    for page in nav.pages:
        title = page.parent.title if page.parent else "Start here"
        sections.setdefault(title, []).append((page.title, page.file.src_uri))
    lines = [f"# {config.site_name}", "", f"> {config.site_description}"]
    for title, pages in sections.items():
        lines.extend(["", f"## {title}", ""])
        lines.extend(f"- [{label}]({urljoin(config.site_url, path)})" for label, path in pages)
    files.append(File.generated(config, "llms.txt", content="\n".join(lines) + "\n"))


def on_page_context(context, page, config, nav):
    if page in nav.pages or page.file.src_uri in SITE_PAGES:
        # Keep the source paths so links between guides, examples and proofs work in Markdown.
        path = Path(config.site_dir, page.file.src_uri)
        path.parent.mkdir(parents=True, exist_ok=True)
        text = page.markdown
        if page.file.src_uri in SITE_PAGES:
            intro = page.meta.get("description", "")
            text = f"# {page.title}\n\n{intro}\n\n{text}".strip() + "\n"
        path.write_text(text, encoding="utf-8")
        context["markdown_url"] = page.file.src_uri
    if page.file.src_uri == "playground.md":
        context["examples"] = [
            {
                "title": title,
                "name": Path(path).name,
                "source": (ROOT / "examples" / path).read_text(),
            }
            for title, path in EXAMPLES.items()
        ]


def on_serve(server, config, builder):
    from website.playground import with_api

    server.set_app(with_api(server.get_app()))
    return server
