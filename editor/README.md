# Editing a process

The optional language server uses Node.js 20 or later and the `vscode-languageserver` library to speak the Language Server Protocol (LSP). It sends your unsaved buffer to the local `vow` executable over standard input. It never writes a file or refreshes a lock. If you only use the `vow` CLI, you can skip this setup.

From the extracted bundle or the repository root, run the following command.

```sh
npm ci --prefix editor --ignore-scripts
```

Configure an LSP client to launch `node /absolute/path/to/editor/server.mjs` over standard input and output. Put `vow` on the editor's `PATH` or set `VOW_BIN` to the absolute path of the executable. From the root of a source checkout, run `export VOW_BIN="$PWD/target/vow"` before starting your editor.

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

Open [Sale.vow](../examples/checkout/Sale.vow). Replace `Order` in the first source field with `Unknown`. The editor should report `V104` on the changed line. Undo the edit. Hover over `Order` to see where it came from. After a successful check, try completion just after `Desk.` in the start rule. Suggestions taken from a previous valid buffer are labeled.

Every source uses `.vow`. The compiler reads the unsaved text to choose the checks. Processes get type and rule checks. Libraries resolve their imports. Flows check links, fields, completion and shared resources. Hover over a qualified event to see its payload. Standalone migrations and histories get syntax checks. Check their meaning against the relevant processes with `diff --migration` and `run`.

The server reads dependencies and locks from disk. Saving a library rechecks open processes. Review changed imports before running [`vow lock`](../LANGUAGE.md#running-the-compiler). For an expensive analysis the editor may time out after 15 seconds. Use the command line to see the full result.

To test the protocol from the bundle root, run `VOW_BIN="$PWD/vow" npm --prefix editor test`. In a checkout, build the compiler first and run `npm --prefix editor test`.
