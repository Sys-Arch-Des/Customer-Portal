# Machine 4 · shared infrastructure (Azure)

Source of truth for what runs on `rs-sq7-machine4`. Change it here first (reviewed PR), then deploy.

| Item | Value |
|---|---|
| VM | `rs-sq7-machine4`, Standard_B2s (resize to B2ms on 2 Jan), Ubuntu 24.04, resource group `rg-roomscanner-sq7`, Malaysia West |
| Public | `roomscanner-sq7.malaysiawest.cloudapp.azure.com` (85.211.248.77). NSG allows TCP 80/443 and UDP 41641 only |
| Tailnet | `machine4` (`tag:machine4`). SSH: `ssh azureuser@machine4` (admins only) |
| Ports on the tailnet | 443 Caddy · 8080 CP Gateway · 8081 PP Gateway · 8761 CP Eureka · 8762 PP Eureka · 9094 Kafka |

## Laptop checks for M2-08

With Docker, Tailscale and Node 22 running, execute `node deploy/check-laptop.mjs 3` from the repo
root. Use `1` (Dinh) or `2` (Tri) for the backend machines and `3` (Long) for the frontend.
Attach the timestamped output to [#32](https://github.com/Sys-Arch-Des/Customer-Portal/issues/32).
The check starts a disposable Linux container, reads Docker's memory limit and measures both the
container filesystem and checkout drive. The proposed smoke-test minimums are 2 GiB of Docker RAM
and 10 GiB free on each filesystem. A full-stack deployment needs a separate load test.

Machines 1 and 2 require `tag:cp-backend` and Machine 3 requires `tag:cp-frontend`. The tailnet
admin should confirm the device owner and tag before changing a personal device's identity.
Run the check again after tagging. Send [the connection guide](team13.md) privately to Team 13,
confirm membership of `group:team13` with the tailnet admin, and record the acknowledgement
and policy test result without posting anyone's login.

## Broker access and deployment

**Hold the live cutover until both teams settle the [topic conflict](team13.md#connect-a-pp-client).**
The shared broker enforces #32. The local development stack in `infra/` is independent.

| Client | Path | Authorization |
|---|---|---|
| CP and PP services | Tailscale → `machine4:9094` → SCRAM-SHA-512 | Write own `rs.cp.` or `rs.pp.` prefix, read named topics, use own group prefix |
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
scp -r deploy/machine4/{compose.yaml,Caddyfile,kafka,preflight.sh} azureuser@machine4:/opt/machine4/
ssh azureuser@machine4 'cd /opt/machine4 && bash preflight.sh && docker compose up -d'
```

Generate two different secrets with `openssl rand -hex 32` and store them separately in the approved
secret manager. From Bash on the VM in `/opt/machine4`, run this once after Kafka is ready or during
a coordinated rotation. It updates both passwords and adds ACLs. It does not revoke old grants.
Inspect the ACL list for existing wildcard grants before allowing clients to connect.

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
Compare topics and offsets to the backup, then verify both teams' authorized operations and
denied writes with non-business test data before recording the deployment in #32.

### Local and CI verification

Run `node --test deploy/check-laptop.test.mjs`, `bash deploy/machine4/test-preflight.sh` (Python 3)
and `bash deploy/machine4/test-kafka.sh` from the repo root (Docker Compose 2.24.4+).
The Kafka test generates throwaway secrets in a unique
Compose project with no published ports, recreates Kafka and checks allowed reads and writes,
denied cross-prefix writes and authentication failure. It removes only the test project and its volume.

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
