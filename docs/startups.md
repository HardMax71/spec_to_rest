# Five startup workflows to stress-test

What if an invoice is paid but the bank's response never arrives? What if a robot picks a tote after you ask it to stop? Each example pairs a decision with evidence that could arrive late, twice or in the wrong order.

These are fictional policies inspired by public product descriptions. They use synthetic IDs. Run the commands from the unpacked bundle, or replace `./vow` with `./target/vow` in a source checkout. No command here contacts a provider.

## Accounts payable

A clerk enters an invoice for $87.50. The amount is below the usual $5,000 review threshold, but the vendor changed their payment destination. Can one person release it?

```sh
./vow run examples/startups/Invoice.vow
```

In [ChangedAccountAndLostReply](../examples/startups/Invoice.vow), the vendor desk must confirm the new destination. The person who entered the invoice cannot sign. The controller must be different from both that person and the manager. A known destination still needs two signatures at exactly $5,000.

Once treasury releases the transfer, a timeout requests a bank query. Try sending a second release or a receipt one cent too high. The original amount and destination stay pending until the bank confirms payment or definitive failure. The host must authenticate each signer, bind the destination to an immutable account snapshot and deduplicate payment instructions. A failed transfer goes to the desk for resolution.

[FullSeam](https://www.ycombinator.com/companies/fullseam) describes accounting agents that work across existing systems. Here the agent extracts an amount. The accounting system independently checks it against the purchase order and receipt.

## Releasing an AI agent

[Quality and privacy](../examples/startups/agents/Gate.vow) run independently on the same build. Either reviewer can block it. An uncertain finding goes to a human. A second automated report cannot override that review. The [rollout](../examples/startups/agents/Rollout.vow) waits for both verdicts, then reserves a single live trial slot when the owner starts the trial.

```sh
./vow check examples/startups/agents/release.vow
./vow run examples/startups/agents/Rollout.vow
```

Try to prove that every approved promotion eventually goes live. **This command should fail with V413.**

```sh
./vow verify examples/startups/agents/release.vow \
  'AG(Rollout.Promoting implies AF(Rollout.Released))' --all-inputs
```

Both gates pass, the trial looks healthy and the owner approves. Then the window closes before the router confirms promotion. Recovery takes long enough to alert the on-call engineer. The router eventually confirms restoration of the previous build. The [flow](../examples/startups/agents/release.vow) checks that recovery remains possible and must complete once rollback starts, assuming enabled events keep arriving.

The following check asks whether a second trial can start while the first still needs recovery. It uses a larger search budget for the two cases.

```sh
./vow verify examples/startups/agents/release.vow \
  'AG(Rollout.Incident[1] implies not Rollout.Sampling[2])' \
  --cases 2 --all-inputs --budget 6000000
```

[Agnost AI](https://www.ycombinator.com/companies/agnost-ai) describes evaluation of production agent traces. This example leaves scoring, routing, authentication and timers to the host. A router must prevent a delayed promotion command from undoing a later rollback.

## Robot warehouse

Two cells share one operator. In [PickCrossesStop](../examples/startups/robotics/Pick.vow), the robot succeeds after the cancellation request. The dock has to acknowledge a return. A late empty-cell report cannot release the inventory.

```sh
./vow run examples/startups/robotics/Pick.vow
./vow run examples/startups/robotics/Custody.vow
./vow verify examples/startups/robotics/warehouse.vow \
  'AG(not (Pick.Assisted[1] and Pick.Assisted[2]))' \
  --cases 2 --all-inputs --budget 1000000
```

The [warehouse flow](../examples/startups/robotics/warehouse.vow) assumes a separate dock crew can divert a jammed tote to quarantine before an operator takes the job. A warehouse record must match both the tote and its destination. A discrepancy goes to a clerk. The [stock commitment](../examples/startups/robotics/Custody.vow) remains open during reconciliation.

[Deploy Robotics](https://www.ycombinator.com/companies/deploy-robotics) describes handing exceptions to remote operators. The host here owns the physical controls, assigns each tote to one case and verifies the handoff.

## Prepaid GPU time

A provider interrupts a funded job. Two meter readings say it consumed 30 and 20 minutes. The first reading is corrected to 24 and the second is reversed. Another four minutes arrive before the meter closes.

```sh
./vow run examples/startups/Compute.vow
```

The [meter journal](../examples/startups/Compute.vow) leaves `120 - 24 - 4 = 92` minutes to restore. The earlier balance of 70 is stale. Once the meter closes, only a wallet receipt for the right lease and 92 minutes clears the credit. In `LastBatchWins`, the last batch consumes the remaining four minutes during cancellation. No credit is due.

[Computable](https://www.ycombinator.com/companies/computable) describes a market for compute capacity. [Spot instances](https://docs.cloud.google.com/compute/docs/instances/spot) illustrate interruption by a provider. The example uses prepaid minutes. The host converts usage to minutes, coordinates any quota amendments with the scheduler and authenticates the final reading.

## Prior authorization paperwork

A payer asks for a referral, denies the revised request and then approves an appeal. What should happen if the first denial arrives a second time?

```sh
./vow run examples/startups/Authorization.vow
```

The [clinic process](../examples/startups/Authorization.vow) matches the request and round. It allows one supplement and one appeal. A further request for documents goes to staff. After the final decision, the delivery clock starts when the desk requests a notice. A receipt must identify the right request, decision record and outcome. A receipt observed after escalation can still prove delivery exactly at the cutoff.

[ClaimGlide](https://www.ycombinator.com/companies/claimglide) describes prior authorization automation. The [CMS overview](https://www.cms.gov/initiatives/burden-reduction/overview/interoperability/frequently-asked-questions/prior-authorization-api) explains the possible payer responses. This example models administrative routing only. The clinic supplies the policy, document contents and notice cutoff.

## Reading the results

A [process check](verification.md) covers typed decisions and replays its named examples. A [flow check](flows.md) also explores accepted event orderings. The completion bounds count accepted events in a finite pool where an enabled step is taken whenever one is available. A silent provider can still leave a real case waiting.

To generate a Scala decision and its tests, run `./vow build examples/startups/Invoice.vow`. For a coordinated application, pass the flow file instead, for example `./vow build examples/startups/agents/release.vow`. See [how to run the generated code](scala.md).
