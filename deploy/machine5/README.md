# Machine 5 on AWS Mumbai

Team 14's PMS infrastructure for [M2-28](https://github.com/Sys-Arch-Des/Customer-Portal/issues/52).
The technical baseline is the [24 December V0.1 signed by Team 14](https://github.com/Sys-Arch-Des/Customer-Portal/blob/936a411947ceb1465b416b10d05fcee27e777e26/docs/pms/PMS-Squad-1-PP-V0.1-Team-14-signed-2026-12-24.pdf), sections 3–5 and 14.
Team 14 deployed Machine 5 on AWS Mumbai on 28 December 2026. The 29 December V0.2
amendment assigns hosting to Team 14 and the Joint software to Squad 1. The signed
V0.1 still names Squad 1 as host. Fresh approval and the D-03 access record remain
on [#52](https://github.com/Sys-Arch-Des/Customer-Portal/issues/52).

| Listener | Purpose |
| --- | --- |
| `machine5:9094` | Team 14 router and broker in this directory |
| `machine5:9095` | Isolated practice fixtures with their own CA, credentials, volumes and database |
| `machine5:9096` | Joint instance of Squad 1 software on the same AWS host, managed separately. Restrict pre-signature tests to approved read-only checks. |

Use the [deployment and data model](architecture.md) to identify which services a
change affects. Running this directory's scripts does not deploy the Joint application.

| Boundary | Configuration |
| --- | --- |
| Host | One Ubuntu 24.04 EC2 m7i-flex.large, encrypted 30 GiB gp3 root disk in ap-south-1. No inbound security group rules. The public address provides outbound access. Administration uses Systems Manager. |
| Machine 5 | Tailscale MagicDNS `machine5:9094` → raw TCP forward to host loopback 19094 → KRaft SASL_SSL with SCRAM-SHA-512. PostgreSQL 16 has no host port. |
| Machine 4 | Existing Team 13 direct traffic and `SQUAD_PP` stay on Machine 4. No bridging to any other broker, PMS or Machine 5. No Team 13 PMS account. |
| Applications | The base stack runs the broker and database. The optional overlay defines two PMS replicas in group `pms.router`. Build the [router](router/) locally and run it with the overlay below. |

## Validate before provisioning

In PowerShell from the repository root, use an authorized AWS profile. These commands do not create resources.

```powershell
aws sts get-caller-identity --region ap-south-1
./deploy/machine5/test-prepare.ps1
$params = @{
    VpcId = '<Mumbai VPC ID>'
    SubnetId = '<public subnet in that VPC>'
}
./deploy/machine5/prepare.ps1 @params
```

By default the stack creates a dedicated EC2 role and instance profile for Systems Manager registration and messaging in Mumbai. It cannot read Parameter Store or application data. To use an existing approved profile instead, set `$params.SsmInstanceProfile` before preflight.
The preflight checks existing instances, the subnet and the template. Also verify an internet gateway route, outbound DNS/HTTPS, permission to create the role and instance profile or use an existing one, and permission to pass the role to EC2. Account login alone does not cover these checks.

The Mumbai account requires a Free Tier–eligible instance and AMI. Confirm eligibility and remaining credits at launch. Compute, disk and public IPv4 usage can incur charges even when a type is eligible. Only after cost approval, add `-Create` to the last command. It submits a new CloudFormation stack named `rs-sq7-machine5` in Mumbai. Wait for CREATE_COMPLETE and check the instance ID in Outputs. The script never updates an existing stack or switches the local AWS region.

## Enroll only the new VM

1. Have the tailnet administrator review [tailnet.hujson](tailnet.hujson), merge its tag and grants with the existing policy, and check for broader grants. Enable MagicDNS and reserve the short name `machine5`. Keep the laptops' identities unchanged.
2. Open an SSM Session Manager shell on the new instance. Run `sudo cloud-init status --wait` and verify `sudo docker compose version`. If cloud-init failed, inspect its logs before continuing.
3. Run `sudo tailscale up --hostname=machine5 --advertise-tags=tag:machine5` and authenticate using the printed device link as an authorized operator. Confirm the tag and exact DNS name with `sudo tailscale status --json`. Never put auth keys in user data, the repository, or Actions logs.
4. Copy the reviewed contents of this directory to a root-owned `/opt/machine5` on the VM. For a published revision, use the following on the VM with the reviewed commit SHA. A private checkout must use an approved credential helper.

```bash
sudo git clone --no-checkout https://github.com/Sys-Arch-Des/Customer-Portal.git /opt/machine5-src
read -r -p 'Reviewed commit SHA: ' revision
[[ "$revision" =~ ^[a-f0-9]{40}$ ]] || exit 1
sudo git -C /opt/machine5-src checkout --detach "$revision"
sudo install -d -m 0750 /opt/machine5
sudo cp -a /opt/machine5-src/deploy/machine5/. /opt/machine5/
sudo bash -c 'cd /opt/machine5 && bash init.sh && bash up.sh && docker compose ps'
```

For staging before the tailnet administrator grants access, run `sudo bash private.sh` from the installation directory after initialization. This starts the private broker and database and provisions the ACLs. It does not enroll the host or configure forwarding. `sudo bash verify-host.sh` checks both services without producing test events. Once the node is authorized, run `sudo bash up.sh` to enable forwarding.

Run `init.sh` once on a fresh installation only. It generates credentials, cluster ID and a private issuer for the `machine5` certificate. Back up `runtime/` securely with the database and broker volumes. Remove the CA signing key from the host to secure offline storage after backup. The broker mounts only its own directory. Plan certificate renewal before day 365. Never commit this directory.

`up.sh` checks the tailnet identity before starting containers, provisioning ACLs and enabling [Tailscale Serve TCP forwarding](https://tailscale.com/docs/reference/tailscale-cli/serve). Do not use Funnel. Verify the service name and the issuer from an approved CP backend node using `openssl s_client -connect machine5:9094 -servername machine5 -CAfile ca.crt -verify_hostname machine5 -verify_return_error </dev/null`. Confirm an unrelated tailnet client cannot connect.

## Broker and data policy

Send only `runtime/platform-14.properties` and the public `runtime/broker/ca.crt` privately to the CP adapter owner. Mount the latter at `/run/secrets/machine5_ca` or adjust the truststore path. Use a unique consumer group beginning with `platform-14.`. Keep PMS credentials on Machine 5. Never reuse Machine 4 passwords.

For each enabled code, the six topics have three partitions, replication factor one and seven days of retention. Automatic topic creation is disabled. The PMS has the converse rights. Literal topic grants constrain access to exactly the six operations. Consumer group ACLs use the platform prefix including its trailing dot.

| Topic suffix after rs.pms. | Producer | Consumer |
| --- | --- | --- |
| in.CODE.request | Platform | PMS |
| in.CODE.response | PMS | Platform |
| out.CODE.request | PMS | Platform |
| out.CODE.response | Platform | PMS |
| in.CODE.events | Platform | PMS |
| out.CODE.events | PMS | Platform |

Only `pms` and `platform-14` are enabled by default. The registry reserves `platform-sq1-pp` and `platform-sq1-cp` as inactive. No partner grant is seeded. Team 9's code remains unassigned. Any future partner needs confirmed D-02/D-03, independent credentials, ACLs, a reviewed registry change and operation-specific grants. Test fixtures cannot establish live partner acceptance.

### Grant first, then publish or republish

On the Team 14 router, the operator provisions the exact `partner_grant` operations
before the PP publishes. For discovery, enable both platforms in different squads,
grant `pms.rooms.search` and `pms.rooms.get`, then include the CP in
`allowedOriginPlatformIds`. The router stores the intersection with the search
grants. `PUBLISHED` acknowledges the version, even if that intersection is empty.
Check the authorized CP can search and open the room before marking T01 complete.
If the grant was missing at publication time, add it and republish with a **higher**
`publicationVersion`. Replaying the same version returns the previous acknowledgement.
New searches check the operation grant again. The router role cannot create grants.
This is the Team 14 installation policy. Confirm §6.2 behaviour separately with the Joint operator.

PostgreSQL initializes the six section 3 tables only on an empty volume. The app role cannot grant access or overwrite an order pin. Keep routing and deduplication records for at least 14 days and until reconciliation completes. A new schema revision requires a migration for existing installations.

## Deploy the router

Use a root shell in /opt/machine5 after installing the checked source and initializing the private services. Keep router.env local. Set a new image tag for each release. Run the additive `001-router.sql` script even on existing installations before switching images. It creates `router_pending`, `router_outbox` and `router_quarantine` if absent and preserves existing rows and grants.

~~~bash
set -eu
umask 077
image=roomscanner-pms:cp14-v2
docker build -t "$image" router
backup=$(mktemp -d /opt/machine5/before-router-XXXXXXXX)
docker compose exec -T postgres pg_dump -Fc -U postgres pms > "$backup/pms.dump"
docker compose exec -T postgres pg_restore -l < "$backup/pms.dump" >/dev/null
docker compose exec -T postgres psql -X -v ON_ERROR_STOP=1 -U postgres -d pms < router/001-router.sql
printf 'PMS_IMAGE=%s\n' "$image" >router.env
docker compose --env-file router.env -f compose.yaml -f compose.pms.yaml up -d --no-deps --pull never --wait pms
bash verify-host.sh
~~~

The router uses an at-least-once outbox. Consumers must deduplicate message IDs. Correlation IDs, order routes and mutation results are stored in PostgreSQL. No automatic purge runs. Monitor disk usage and preserve records for at least 14 days and through reconciliation. A restart refreshes subscriptions after registry changes. The broker ACL must be provisioned first. Each grant uses the exact operation stem, for example pms.rooms.search. Publication eligibility and active platform records further restrict routing.

To stop just the router, use `docker compose --env-file router.env -f compose.yaml -f compose.pms.yaml stop pms`. Leave the database and pending messages intact. To roll back an upgrade, restore the previous image tag in router.env and rerun the same Compose up command after verifying schema compatibility.

### Delivery failures and recovery

The router uses compact UTF-8. It rejects publications over 900,000 encoded bytes
with `VALIDATION_ERROR`. Search pages stop at 950,000 payload bytes or the requested
limit, whichever comes first. Follow `nextCursor` even for short pages.

Transient failures leave the current and later rows queued for ordered retry.
An envelope above 980,000 bytes or a permanent Kafka record error such as `MSG_SIZE_TOO_LARGE` moves the row to
`router_quarantine` in the same transaction as its removal from the outbox.
Check the error log and query only `seq, topic, reason, failed_at` as a database
operator. Quarantined envelopes can contain private fields. Do not copy them to logs
or issues. Reconcile the message ID and downstream state before any replay. Correct
the size problem first, retain the original message ID for redelivery and never
recreate a capture or refund just because delivery failed.

### Smoke test before enabling any provider

Only use this check with an empty catalogue and no partner grants. It sends three synthetic searches, reads the correlated replies and creates no booking or payment. The short-lived probe receives the CP credentials separately. The router containers never mount those credentials.

~~~bash
docker run --rm --pull never --read-only --user 0:0 --cap-drop ALL --security-opt no-new-privileges \
  --network machine5_default \
  --mount "type=bind,src=$PWD/runtime/platform-14.properties,dst=/run/secrets/cp_client,readonly" \
  --mount "type=bind,src=$PWD/runtime/broker/ca.crt,dst=/run/secrets/machine5_ca,readonly" \
  "$image" python smoke.py
docker compose exec -T kafka /opt/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server 127.0.0.1:9092 --command-config /dev/shm/admin.properties --group pms.router --describe
~~~

Before accepting the service, check both replicas in the same group, grants and per-hop correlation. Test the 5 s local, 8 s forwarded and 3 s inventory timeouts. Permit two origin resends and one PMS forward per attempt. Verify replay protection, lost-create lookup without a duplicate charge or refund, a replica restart, and continued Machine 4 availability on Machine 5 outage. Record simulated and live results separately on #52.

## Check an existing installation

Run these commands in a Systems Manager session. They check status without provisioning resources, changing ACLs or sending PMS messages.

~~~bash
sudo docker compose --env-file /opt/machine5/router.env -f /opt/machine5/compose.yaml -f /opt/machine5/compose.pms.yaml ps
sudo bash /opt/machine5/verify-host.sh
sudo tailscale status
sudo tailscale serve status
~~~

A healthy database and broker alone do not indicate a working PMS route. If the VM is staged privately, confirm that the operator has selected the team tailnet, verify the name and tag, then run `sudo bash /opt/machine5/up.sh`. Confirm connectivity from an authorized CP backend and complete the application checks above.

## Startup and recovery

The manual [start workflow](../../.github/workflows/machine5-start.yml) requires main, an AWS [GitHub OIDC trust](https://docs.github.com/en/actions/how-tos/secure-your-work/security-harden-deployments/oidc-in-aws) restricted to `repo:Sys-Arch-Des/Customer-Portal:ref:refs/heads/main` and audience `sts.amazonaws.com`, and [start-only permissions](start-role-policy.json) with both placeholders replaced. Set repository variables `MACHINE5_START_ROLE_ARN` and `MACHINE5_INSTANCE_ID`. It checks EC2 health only. Confirm Tailscale, containers, consumer lag and an authenticated round trip after startup.

Before stopping, drain writes and reconcile open payments. To withdraw the route use `sudo tailscale serve --tcp=9094 off`. Stop EC2 to pause compute charges. Storage still costs money. The root volume and Docker data are deleted on termination. Verify backups before deleting or replacing the stack. Never run `down -v` against deployed data.

## Tests

Run `bash deploy/machine5/test-infra.sh` on a disposable Linux Docker host or use the path-filtered CI workflow. It uses a new temporary project and volumes, generates independent secrets, recreates both containers and checks a TLS/SCRAM round trip and a forbidden write. It also builds the router, uses a disposable router_test database for synthetic provider tests, and exercises Kafka requests with two replicas, one replica and both replicas restored. It does not enroll a device or call AWS.
