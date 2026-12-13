import { source } from "@/lib/source";
import {
  DocsBody,
  DocsDescription,
  DocsPage,
  DocsTitle,
  EditOnGitHub,
  PageLastUpdate,
} from "fumadocs-ui/page";
import { BookOpen } from "lucide-react";
import { notFound } from "next/navigation";
import { getMDXComponents } from "@/components/mdx";
import { getGitLastModified } from "@/lib/git-timestamp";
import type { Metadata } from "next";

const REPO_OWNER = "HardMax71";
const REPO_NAME = "vowfox";
const REPO_BRANCH = "main";

export default async function Page(props: {
  params: Promise<{ slug?: string[] }>;
}) {
  const params = await props.params;
  const page = source.getPage(params.slug);
  if (!page) notFound();

  const isHome = !params.slug || params.slug.length === 0;
  const MDX = page.data.body;
  const playground = page.url === "/playground";
  const repoRel = `docs/content/docs/${page.path}`;
  const editUrl = `https://github.com/${REPO_OWNER}/${REPO_NAME}/edit/${REPO_BRANCH}/${repoRel}`;
  const lastModified = playground ? null : getGitLastModified(repoRel);

  return (
    <DocsPage
      toc={page.data.toc}
      full={page.data.full}
      className="xl:pt-12"
      {...(playground && { footer: { enabled: false }, breadcrumb: { enabled: false } })}
    >
      <header className="space-y-2">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <DocsTitle id={isHome ? "vowfox" : undefined} className="text-2xl tracking-tight sm:text-3xl">
            {isHome ? "Vowfox" : page.data.title}
          </DocsTitle>
          {playground && (
            <a
              href="/spec-language"
              className="inline-flex items-center gap-2 text-sm font-medium text-fd-muted-foreground hover:text-fd-foreground"
            >
              <BookOpen className="size-4" /> Language reference
            </a>
          )}
        </div>
        {!isHome && !playground && (
          <DocsDescription className="mb-0 text-base leading-7">{page.data.description}</DocsDescription>
        )}
      </header>
      <DocsBody className="docs-content">
        <MDX components={getMDXComponents()} />
      </DocsBody>
      {!playground && (
        <div className="flex flex-wrap items-center justify-between gap-2">
          <EditOnGitHub href={editUrl} className="text-sm" />
          {lastModified && <PageLastUpdate date={lastModified} />}
        </div>
      )}
    </DocsPage>
  );
}

export function generateStaticParams() {
  return source.generateParams();
}

export async function generateMetadata(props: {
  params: Promise<{ slug?: string[] }>;
}): Promise<Metadata> {
  const params = await props.params;
  const page = source.getPage(params.slug);
  if (!page) notFound();

  return {
    title: page.data.title,
    description: page.data.description,
  };
}
