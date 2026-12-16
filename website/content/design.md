---
template: controls.html
title: Design system
hide: [navigation, footer]
search:
  exclude: true
---

# Design system

Switch themes to check the same controls used on the [homepage](index.md), in the [guides](get-started.md) and in the [playground](playground.md).

## Typography

Use Inter for reading and actions. Reserve JetBrains Mono for source, filenames, commands and compiler output. Use regular weight for text, semibold for actions and bold for headings. Only the homepage headline scales with the viewport.

<div class="display">Check your<br>business rules</div>

| Role | Size (px) | Sample |
| --- | --- | --- |
| Page title | 32 | <span style="font-size:var(--title);font-weight:var(--bold)">Getting started</span> |
| Section | 24 | <span style="font-size:var(--section);font-weight:var(--bold)">Check a rule</span> |
| Subheading | 20 | <span style="font-size:var(--lead);font-weight:var(--bold)">At the limit</span> |
| Body | 16 | <span style="font-size:var(--body)">A manager approves the refund.</span> |
| Navigation and controls | 14 | **Open playground** |
| Code and output | 14 | `vow check refunds.vow` |
| Caption | 12 | <small>One file per check</small> |

## Color and feedback

Use orange for emphasis, links and focus. Pair every status color with a word.

<div class="swatches">
  <span style="--sample:var(--ink)">Text</span>
  <span style="--sample:var(--muted)">Secondary</span>
  <span style="--sample:var(--line)">Border</span>
  <span style="--sample:var(--surface)">Surface</span>
  <span style="--sample:var(--brand)">Accent</span>
  <span style="--sample:var(--link)">Link</span>
  <span style="--sample:var(--syntax)">Type</span>
</div>

<div class="wa-brand-orange wa-cluster wa-gap-xs wa-cloak">
  <wa-badge variant="neutral" appearance="outlined">Ready</wa-badge>
  <wa-badge variant="success" appearance="outlined">Passed</wa-badge>
  <wa-badge variant="warning" appearance="outlined">Inconclusive</wa-badge>
  <wa-badge variant="danger" appearance="outlined">Failed</wa-badge>
</div>

## Actions

Give the main action a solid fill. Use an outline for a second choice and a link for navigation.

<div class="actions">
  <a class="md-button md-button--primary" href="../get-started/">Get started</a>
  <a class="guide" href="../playground/">Open playground</a>
</div>

<div class="wa-brand-orange wa-cluster wa-gap-xs wa-cloak">
  <wa-select aria-label="Example" value="refunds">
    <wa-option value="refunds">Refund approval</wa-option>
    <wa-option value="stock">Warehouse packing</wa-option>
  </wa-select>
  <wa-button appearance="plain" href="../docs/language/">Language guide</wa-button>
  <wa-button appearance="outlined" href="../docs/scala/">Generated Scala</wa-button>
  <wa-button variant="brand" href="../playground/">Edit example</wa-button>
  <wa-button disabled>Disabled</wa-button>
</div>

## Spacing and corners

Use a 4 px grid. Leave 8 px between related controls, 12 px between groups, 16 px inside panels and 32 px between sections. Use 4 px corners for inline code, 8 px for buttons and 12 px for panels.

```text
on Inspector.Passed when amount < limit -> Requested emit Refunds.Pay(amount)
  else -> Review(amount)
```

## Motion

The fox moves briefly when the page loads. The output fades in when the result changes. With reduced motion enabled, both appear immediately.

Change shared values in `website/theme/assets/system.css`. Keep page layout in `site.css` and editor layout in `website/src/playground.css`.
