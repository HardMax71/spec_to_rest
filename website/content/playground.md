---
template: playground.html
title: Playground
description: Try a sample rule, check the outcome and download the file.
hide: [navigation, toc, footer]
---

Start with **Refund approval**. After inspection passes, a refund at the limit needs a manager. On line 15, change `amount < limit` to `amount <= limit`. Leave line 18 alone. It records what the shop expects.

Choose **Check** to see [why the refund fails](docs/results.md#why-did-the-refund-fail). **Reset** restores the selected example. Check again to see it pass. Switching examples keeps your edits until you leave the page.

The first check can take a few seconds while the compiler starts. If the connection fails, choose **Check** again. Your edits stay in the editor.

Use sample data only. The public playground sends the initial example to the compiler on Fly.io. After you edit it, **Check** and **Generate Scala** send the current file. Generating code also creates tests. Neither action runs the generated application. [Check private rules on your computer](docs/install.md).
