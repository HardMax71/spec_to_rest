---
template: playground.html
title: Playground
description: Try a sample rule, check the outcome and download the file.
hide: [navigation, toc, footer]
---

Start with **Refund approval**. After inspection passes, a refund at the limit needs a manager. On line 15, change `amount < limit` to `amount <= limit`. Leave line 18 alone. It records what the shop expects.

Choose **Check** to see [why the refund fails](docs/results.md#why-did-the-refund-fail). **Reset** restores the selected example. Check again to see it pass. Switching examples keeps your edits until you leave the page.

If **Check** is unavailable, you can still edit and download the file. [Run it on your computer](docs/install.md) or [try the illustrated example](index.md#does-a-refund-at-the-limit-need-approval).

Use sample data only. With a live compiler, **Check** and **Generate Scala** send one file to the server. Generating code also creates tests. Neither action runs the generated application.
