# Published mappings

The mappings installed Kraken clients download for game builds they don't bundle. Only the Build workflow writes to
this branch (`.github/scripts/publish-mappings.sh` on `master`), each time a commit to `master` is released.

`v<format>/<sha256>.json` is the mapping made from the `osclient.exe` with that lowercase SHA-256, in mapping format
`<format>`. `<sha256>.json.sig` is the base64 of the Ed25519 signature over the exact bytes of the `.json`, on one
line. The client uses a mapping only if the signature verifies with a key it trusts, the mapping's `sha256` and
`version` match the running game, and its `format` is the one it reads. Files are never deleted; a file changes only
when the same build's mapping is corrected.

See `docs/developer/mapping-format.md` on `master`.
