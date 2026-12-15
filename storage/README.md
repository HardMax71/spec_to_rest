# Run one replicated case pool

Use `vow-store` when several workers share a scarce resource and must agree on who acquired it. Each member holds a copy of the same pool on its own disk. The worker runs the ordinary `vow` executable locally and publishes a complete proposal through [conditional writes](../FLOWS.md#run-workers-on-separate-machines).

The store is an optional preview for small pools. One group serves one pool of up to **524,256 bytes**, including the history. Leave room for acknowledgments, timers and claims. Monitor the size of the bytes returned by `read()`. Choose a larger store before the log reaches the limit. There is no automatic rollover or live membership change.

## Test on one machine

From the root of the unpacked bundle, run the following command on Linux with Node.js 20 or later and OpenSSL 3.

```sh
VOW_BIN="$PWD/vow" VOW_STORE="$PWD/vow-store" node --test storage/cluster.test.mjs
```

The [test](cluster.test.mjs) creates temporary certificates, ports and directories. It starts three processes, stops the leader, races two workers, isolates the survivor and restarts the group. It verifies the final bytes and version before cleaning up. It never uses an existing pool.

## Start a new group

For three independent failure domains, use three hosts with persistent local disks. Choose stable, distinct IP addresses and the same odd number of voters on every host. The server requires at least three. Restrict access to the peer port to group members and the HTTPS port to trusted workers.

Use separate certificate authorities for the group and its workers. Supply PEM files containing only CA certificates. You can include both old and new authorities during rotation. At startup the store rejects any CA public key listed in both files. Keep the two certificate hierarchies independent, including their intermediate authorities.

Give each member its own certificate and private key. The member certificate needs its IP address as a subject alternative name and usage for both TLS servers and clients. Workers need client certificates. Every worker accepted by this group has read and replace access to the whole pool. Keep different trust domains in separate groups. Protect the keys, database and snapshots, including at rest.

Set `MEMBER_IP` on each host to its own address. Replace these documentation addresses with the same real membership on all three hosts. Use a new directory on each persistent volume. Run this command once on each host for a **new cluster**.

```sh
./vow-store -init -data /var/lib/vow/pool-a \
  -peer "$MEMBER_IP:9444" -listen "$MEMBER_IP:9443" \
  -members 192.0.2.11:9444,192.0.2.12:9444,192.0.2.13:9444 \
  -cert member.crt -key member.key -peer-ca members.crt -worker-ca workers.crt
```

For normal service restarts omit `-init` and keep the other arguments and the data directory. Initialization refuses an existing directory. Restart refuses a different voter list, a different local identity or missing Raft data. Never initialize replacements for missing voters in an existing group.

## Connect a worker

This Node.js example runs from the bundle root. Use your own addresses and credentials. Only the leader serves the pool. The [client](client.mjs) probes the configured members over mutual TLS and chooses a leader for each operation.

```js
import { readFile } from "node:fs/promises"
import { poolStore } from "./storage/client.mjs"
import { transact } from "./examples/workers/transaction.mjs"

const store = poolStore([
  "https://192.0.2.11:9443",
  "https://192.0.2.12:9443",
  "https://192.0.2.13:9443",
], {
  ca: await readFile("members.crt"),
  cert: await readFile("worker.crt"),
  key: await readFile("worker.key"),
})

const result = await transact(store, "./vow", "examples/studio/batch.flow",
  "A", "post", ["--id", "open", "--at", "0", "Slot.Desk.Open"])
console.log(result.status)
```

The client never automatically retries a write. On a conflict, reload and reconsider the operation. After a timeout, retry a post with its original event ID and identical input. For an unconfirmed claim, wait for the lease to expire before trying again. Only deliver work from a confirmed claim. The recipient still needs an idempotency key.

## What survives a failure

The [replicated state machine](pool.go) uses [HashiCorp Raft](https://pkg.go.dev/github.com/hashicorp/raft) and [BoltDB](https://pkg.go.dev/github.com/hashicorp/raft-boltdb/v2). The leader includes a fresh random 128-bit version in each proposed write. All replicas compare the expected version inside the same operation that installs the new bytes. The local log and snapshots retain the version.

Even reads go through the log. This costs a round trip to a majority and a durable write. A positive `/ready` response is just a routing hint. A member can lose leadership before the next request. The [Raft paper](https://raft.github.io/raft.pdf) and [maintainer discussion of linearizable reads](https://github.com/hashicorp/raft/issues/359) describe the stale-read problem. The [Jepsen analysis of etcd](https://jepsen.io/analyses/etcd-3.4.3) illustrates why the choice of read protocol matters when testing failover.

- A three-member group can make progress with two healthy communicating members. Restore connectivity or restart stopped members using their original data if there is no majority.
- A lost reply leaves the commit uncertain. Reconcile from the authoritative history. A local copy of a proposal cannot establish that it won.
- Loss of a majority of disks, changing the voter set and recovery from old backups need an operator-led migration. Stop workers and fence the old group before moving a reconciled pool to a new one. Use a new group identity, certificates, endpoints and version. Never expose an older snapshot as the current version to live workers.
- The [serialization proof](../VERIFICATION.md#conditional-storage-writes) assumes an atomic store with fresh versions. It does not verify the Raft implementation, storage hardware or randomness. Fault tests cover the documented scenarios on one machine.
