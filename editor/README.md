# Check rules while editing

You can spot a misspelled type, look up a field or complete an event name while editing a `.vow` file. Install the optional language server if your editor supports the Language Server Protocol (LSP).

The server sends unsaved text to your [local compiler](../docs/install.md). It can suggest formatting changes. It never writes a source file or updates a dependency lock.

## Connect your editor

Install Node.js 20 or later and npm. The `vscode-languageserver` library handles the editor protocol. Keep the unpacked compiler and its runtime together.

Install the dependencies from the root of the unpacked bundle or repository.

```sh
npm ci --prefix editor --ignore-scripts
```

Tell the editor to start `node /absolute/path/to/editor/server.mjs` over standard input and output for `.vow` files.

Put `vow` on the editor's `PATH` or set `VOW_BIN` to its absolute path. In a source checkout, run `export VOW_BIN="$PWD/target/vow"` before starting the editor.

## Neovim

This configuration uses the [Neovim 0.11 LSP API](https://github.com/neovim/neovim/blob/v0.11.3/runtime/doc/lsp.txt) and [file type detection](https://github.com/neovim/neovim/blob/v0.11.3/runtime/doc/lua.txt). Change `root` to the directory containing the extracted bundle.

```lua
local root = vim.fn.expand("$HOME/tools/vow")
vim.filetype.add({
  extension = { vow = "vow" },
})
vim.lsp.config("vow", {
  cmd = { "node", root .. "/editor/server.mjs" },
  cmd_env = { VOW_BIN = root .. "/vow" },
  filetypes = { "vow" },
})
vim.lsp.enable("vow")
```

## Try it

1. Open [Sale.vow](../examples/checkout/Sale.vow). Replace `Order` in the first source field with `Unknown`. Expect `V104` on the edited line.
2. Undo the edit. Hover over `Order` to see its origin.
3. After a successful check, request completion after `Desk.` in the start rule. Suggestions from the previous valid buffer carry a label.

## When a check looks incomplete

| Symptom | Next step |
| --- | --- |
| A dependency still has its old type | Save the library. Imports and locks come from disk. Saving rechecks open processes. Review changes before [updating the lock](../docs/language.md#reviewing-changes). |
| Only syntax was checked | Pair the history with its process using `run`, or check a migration with `diff --migration`. |
| A large flow times out | The editor stops each compiler call after 15 seconds. Run `vow check` directly to see the full result. |
| The server never starts | Test the protocol with `VOW_BIN="$PWD/vow" npm --prefix editor test` in the bundle. In a checkout, build the compiler first and run `npm --prefix editor test`. |
