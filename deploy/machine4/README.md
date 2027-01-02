# Machine 4 · shared infrastructure (Azure)

Source of truth for what runs on `rs-sq7-machine4`. Change it here first (reviewed PR), then deploy.

| Item | Value |
|---|---|
| VM | `rs-sq7-machine4`, Standard_B2s (resize to B2ms on 2 Jan), Ubuntu 24.04, resource group `rg-roomscanner-sq7`, Malaysia West |
| Public | `roomscanner-sq7.malaysiawest.cloudapp.azure.com` (85.211.248.77). NSG allows TCP 80/443 and UDP 41641 only |
| Tailnet | `machine4` (`tag:machine4`). SSH: `ssh azureuser@machine4` (admins only) |
| Ports on the tailnet | 443 Caddy · 8080 CP Gateway · 8081 PP Gateway · 8761 CP Eureka · 8762 PP Eureka · 9094 Kafka |

## Laptop checks for M2-08

Follow the [Machines 1–3 setup](../../infra/tailnet/README.md). Keep each laptop on its
personal login. Only the Tailscale containers carry tags (`tag:cp-backend` for `cp-m1`
and `cp-m2`, `tag:cp-frontend` for `cp-m3`). Run the shared `check-docker.ps1` or
`check-docker.sh` with the corresponding machine ID for its resource thresholds.
Attach the output to [#32](https://github.com/Sys-Arch-Des/Customer-Portal/issues/32).

Send [the connection guide](team13.md) privately to Team 13,
confirm membership of `group:team13` with the tailnet admin, and record the acknowledgement
and policy test result without posting anyone's login.

## Broker access and deployment

The shared broker follows [contract §3](team13.md#connect-a-pp-client).
The local development stack in `infra/` is independent.

| Client | Path | Authorization |
|---|---|---|
| CP and PP services | Tailscale → `machine4:9094` → SCRAM-SHA-512 | Write each outbound topic and read each inbound topic by literal name. Only consumer groups use team prefixes. |
| Operator and single-node broker | Container loopback 9092 and controller 9093 | Ephemeral broker identity in RAM, no published ports |
| Broker storage | `/var/lib/kafka/data` → `kafka_data` | KRaft metadata, SCRAM verifiers, ACLs and topic data survive container recreation |

No automatic topic creation. This plan uses Tailscale encryption with Kafka SASL_PLAINTEXT.
Confirm this transport, topic list, 72-hour retention, per-partition 1 GiB retention limit and
dead-letter handling under D2 with the partner. For CP clients follow the [PP settings](team13.md)
with the CP credential. Override `spring.kafka.consumer.group-id` with `rs.cp.<service>` and
`cp.messaging.reply-consumer-group` with `rs.cp.<service>.replies.<unique-instance>` for each
reply listener. Keep each instance's reply group distinct.

### Protect existing broker data

1. Coordinate a maintenance window. On the VM record the running broker's topic list, offsets,
   cluster ID and effective `log.dirs` before changing files. Back up the original Compose files
   and private environment. Keep the original cluster ID.
2. The previous image default writes to `/tmp/kraft-combined-logs`, outside the named volume.
   If the old container uses that path, **do not recreate it**. Stop writers and the broker,
   snapshot the VM disk, and use `docker cp -a` on the stopped container to back up the entire
   data directory, including `meta.properties` and the KRaft metadata partition.
3. Restore that backup into an empty `machine4_kafka_data` volume with ownership 1000:1000.
   Verify the copied files and cluster ID before retiring the old stopped container. If the volume
   already contains data, stop and reconcile the two copies first. Never use `down -v` on the VM.
   For rollback, restore the snapshot and previous configuration before allowing writers back in.

### After review and migration

Keep `/opt/machine4/.env` on the VM only (mode 600). See [.env.example](.env.example).
Set `MACHINE4_TAILNET_IP` to the output of `tailscale ip -4` on the VM. Confirm Tailscale is
up before starting Compose. Run the read-only preflight before replacing the container.

```sh
az vm start -g rg-roomscanner-sq7 -n rs-sq7-machine4        # if deallocated
scp -r deploy/machine4/{compose.yaml,Caddyfile,kafka,preflight.sh,sysctl.d} azureuser@machine4:/opt/machine4/
ssh azureuser@machine4
```

On Machine 4, record the previous value and check for an existing override before installing.
Ubuntu applies this setting during boot, before Docker restores containers. It lets **all**
processes in the host network namespace bind an IPv4 address before it is assigned. Kafka
still publishes only on the configured Tailscale address. Keep the firewall rules in place.

```sh
cd /opt/machine4
sysctl -n net.ipv4.ip_nonlocal_bind
sudo install -m 0644 sysctl.d/90-machine4-kafka.conf /etc/sysctl.d/
sudo sysctl -p /etc/sysctl.d/90-machine4-kafka.conf
bash preflight.sh && docker compose up -d
```

Generate two different secrets with `openssl rand -hex 32` and store them separately in the approved
secret manager. From Bash on the VM in `/opt/machine4`, run this once after Kafka is ready or during
a coordinated rotation. Provisioning updates both passwords, removes the previous `rs.cp.`
and `rs.pp.` prefix Write grants for their respective users and applies the 16 topic rules.
Inspect the ACL list for unrelated or wildcard grants before allowing clients to connect.

```bash
admin() {
  docker compose exec -T kafka "/opt/kafka/bin/kafka-$1.sh" \
    --bootstrap-server 127.0.0.1:9092 --command-config /dev/shm/admin.properties "${@:2}"
}
admin topics --list
admin acls --list
(
  set +x
  read -rs -p 'CP secret: ' cp && echo
  read -rs -p 'PP secret: ' pp && echo
  printf '%s\n' "$cp" "$pp" | docker compose exec -T kafka bash /machine4/provision.sh
)
admin acls --list
```

Use `admin topics --create --if-not-exists --topic <approved-topic>` for each agreed topic.
Run `docker compose exec -T kafka bash /machine4/provision-cp-internal.sh` for the five CP-only event topics
and six internal request/reply pairs. Booking and Membership share `rs.cp.payment.checkout.request` and
`rs.cp.payment.checkout.response`. Events keep 72 hours of retention. The script also updates existing
internal request/reply topics to 15 minutes of retention with 5-minute segment rolls, limiting how long
contact addresses and checkout URLs remain on the broker. Segment cleanup is asynchronous. Coordinate
the first run because older records can be deleted. Shared CP/PP topics are unaffected.
Compare topics and offsets to the backup, then verify both teams' authorized operations and
denied writes with non-business test data before recording the deployment in #32.

### Coordinated switch to internal Kafka calls (#142)

Verify all six pairs and CP-only permissions before the switch. Pause new checkout traffic, drain
in-flight work and roll Booking, Payment, Identity and Notification together. Mixed versions can
leave callers without a responder. Check both Booking and Membership checkout, contact lookup,
quote, retry, binding and refund before reopening traffic. If verification fails, roll the four
services back together. Keep the checkout pair for Membership and preserve committed offsets.

### PP internal topics and CP event notifications (#161)

After the initial credentials and group grants are in place, run
`docker compose exec -T kafka bash /machine4/provision-pp-topics.sh`.
This is safe to repeat without rotating passwords. All seven topics use one partition and one replica.

| Topics | Writer | Reader | Cleanup |
| --- | --- | --- | --- |
| `pp.search.top.request`, `pp.search.top.response` | PP | PP | Broker default |
| `pp.booking.check.request`, `pp.booking.check.response` | PP | PP | Broker default |
| `pp.rating.events`, `pp.profile.events` | PP | PP | Compact, requires a non-null record key |
| `rs.cp.event.notification` | PP | CP | Broker default |

Use the existing `rs.pp.` and `rs.cp.` consumer group prefixes. PP Rating keys its events by
`providerId`. Keep CP's `rs.cp.rating.events` separate.

### Verify an unattended boot

After cutover, use the next scheduled deallocation and start or an agreed maintenance
window. Before any manual Compose commands, check `sysctl -n net.ipv4.ip_nonlocal_bind`
returns `1`, `docker compose ps kafka` shows a running broker and the mapping matches
`tailscale ip -4`. From an authorized client run the [metadata check](team13.md#connect-a-pp-client)
against `machine4:9094`. Record the start run, VM boot time, binding and client result in #32.
If it fails, capture `journalctl -b -u systemd-sysctl -u docker -u tailscaled` privately
before recovery. To roll back the boot change, remove only the new
`/etc/sysctl.d/90-machine4-kafka.conf` and run `sudo sysctl -w net.ipv4.ip_nonlocal_bind=0`
if the previous value was zero. Restore any previous override and check Kafka after each boot.

### Local and CI verification

Run `bash deploy/machine4/test-preflight.sh` (Python 3), `bash deploy/machine4/test-early-bind.sh`
and `bash deploy/machine4/test-kafka.sh` from the repo root (Linux containers, Compose 2.24.4+).
The bind test uses isolated network namespaces. The Kafka test uses throwaway credentials
and no published ports. It seeds an old prefix grant, recreates Kafka and tests all 16 sender
writes, partner reads, unauthorized writes and a wrong password. It removes only its test project and volume.

## Night stop and morning start

- 01:00 VN: `self-deallocate.timer` and `self-deallocate.sh` in this folder (installed as `/usr/local/bin/self-deallocate` and in `/etc/systemd/system/`).
  Skip a night: `sudo touch /etc/machine4/keep-running`.
- 08:00 VN: `.github/workflows/machine4-start.yml` (also Actions → "Start Machine 4" → Run workflow).
  Authenticates with GitHub OIDC to the managed identity `id-machine4-start`, using the custom role below, assigned at the `rs-sq7-machine4` resource scope.
  Works from `main` only.

Use the Actions event type, run start time and final VM state as separate evidence.
The [12 December scheduled run](https://github.com/Sys-Arch-Des/Customer-Portal/actions/runs/48990327232/job/150683129535)
authenticated via OIDC and reported `PowerState/running` on attempt 2 at 22:16 VN. It began
at 22:15 VN, so it does not demonstrate availability at 08:00. A manual dispatch is a recovery
option, not evidence for the scheduled start.

### Azure permissions for the start workflow

The [custom role definition](machine4-start-role.json) allows starting the VM and reading its properties and instance status. The workflow submits the start request asynchronously and polls instance status directly.

Use the resource group as the role definition's assignable scope. Assign the role to `id-machine4-start` at the VM resource scope. Check that assignment before removing the identity's previous `Virtual Machine Contributor` assignment at the same VM scope.

```bash
group_scope=$(az group show -n rg-roomscanner-sq7 --query id -o tsv)
vm_scope=$(az vm show -g rg-roomscanner-sq7 -n rs-sq7-machine4 --query id -o tsv)
identity_principal=$(az identity show -g rg-roomscanner-sq7 -n id-machine4-start --query principalId -o tsv)
jq --arg scope "$group_scope" '.AssignableScopes = [$scope]' deploy/machine4/machine4-start-role.json > /tmp/machine4-start-role.json
az role definition create --role-definition /tmp/machine4-start-role.json
az role assignment create --assignee-object-id "$identity_principal" --assignee-principal-type ServicePrincipal \
  --role "RoomScanner Machine 4 Start" --scope "$vm_scope"
az role assignment list --assignee "$identity_principal" --scope "$vm_scope" --include-inherited -o table
```

After merge, run **Start Machine 4** from `main` and confirm the workflow reports `PowerState/running`.
