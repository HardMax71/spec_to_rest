# Replay the two proof shapes

Run from the repository root with Dafny 4.11.0, jq and GNU timeout. Each fragment completes the
first method of the cached OrderService skeleton. The prefix includes its original contract and all
preceding declarations. The remaining unrelated method placeholders are outside this experiment.

```bash
set -eu
work=$(mktemp -d)
record=fixtures/synth-cache/skeletons/26/26bcb0a82a699397fcc0fb3f5a51bc6c0fe0531c38066844bfe270f3017a98b4.json
for arm in inline split
do
  jq -er '.candidate | split("  expect false,")[0]' "$record" > "$work/$arm.dfy"
  cat "fixtures/research/decomposition/$arm.dfy.inc" >> "$work/$arm.dfy"
  time timeout 35s dafny verify --cores 1 --verification-time-limit 30 \
    --log-format "json;LogFileName=$work/$arm.json" "$work/$arm.dfy"
  jq -e --arg arm "$arm" '
    .verificationResults as $rows |
    ($rows | map(select(.outcome == "Correct") | .name)) as $names |
    (["CreateDraftOrder"] + (if $arm == "split" then ["MakeDraft","StoreDraft"] else [] end)) as $expected |
    ((($expected | map(. + " (correctness)")) - $names) | length == 0)
    and ($rows | all(.outcome == "Correct"))
  ' "$work/$arm.json"
  jq '[.verificationResults[].resourceCount] | add' "$work/$arm.json"
done
```

[Study design and limits](../../../docs/content/docs/research/compositional_synthesis_findings.md)
