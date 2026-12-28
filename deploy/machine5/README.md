# Machine 5 on AWS Mumbai

Team 14's proposed PMS infrastructure for [M2-28](https://github.com/Sys-Arch-Des/Customer-Portal/issues/52).
The technical baseline is the [24 December Squad 1 agreement](https://github.com/Sys-Arch-Des/Customer-Portal/blob/936a411947ceb1465b416b10d05fcee27e777e26/docs/pms/PMS-Squad-1-PP-V0.1-Team-14-signed-2026-12-24.pdf), sections 3–5 and 14.
**D-01 still names Squad 1 as host.** Record Team 14's takeover and D-03 access decision on #52 before treating this as an agreed shared endpoint.

| Boundary | Configuration |
| --- | --- |
| Host | One Ubuntu 24.04 EC2 m7i-flex.large, encrypted 30 GiB gp3 root disk in ap-south-1. No inbound security group rules. The public address provides outbound access. Administration uses Systems Manager. |
| Machine 5 | Tailscale MagicDNS `machine5:9094` → raw TCP forward to host loopback 19094 → KRaft SASL_SSL with SCRAM-SHA-512. PostgreSQL 16 has no host port. |
| Machine 4 | Existing Team 13 direct traffic and `SQUAD_PP` stay on Machine 4. No bridging to any other broker, PMS or Machine 5. No Team 13 PMS account. |
| Applications | The base stack runs the broker and database. The optional overlay defines two PMS replicas in group `pms.router`. A compatible reviewed application image is still required. |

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

PostgreSQL initializes the six section 3 tables only on an empty volume. The app role cannot grant access or overwrite an order pin. Keep routing and deduplication records for at least 14 days and until reconciliation completes. A new schema revision requires a migration for existing installations.

## Application handoff and evidence

The application must support the environment and secret files in [compose.pms.yaml](compose.pms.yaml). Confirm compatibility with the schema and resolve the approved image to a digest. In a root shell on Machine 5, export `PMS_IMAGE` and run `docker compose -f compose.yaml -f compose.pms.yaml up -d --wait`. Keep the broker and database volumes. Never substitute a placeholder image or count two containers as proof of routing.

Before accepting the service, check both replicas in the same group, grants and per-hop correlation. Test the 5 s local, 8 s forwarded and 3 s inventory timeouts. Permit two origin resends and one PMS forward per attempt. Verify replay protection, lost-create lookup without a duplicate charge or refund, a replica restart, and continued Machine 4 availability on Machine 5 outage. Record simulated and live results separately on #52.

## Check an existing installation

Run these commands in a Systems Manager session. They check status without provisioning resources, changing ACLs or sending PMS messages.

~~~bash
sudo docker compose -f /opt/machine5/compose.yaml ps
sudo bash /opt/machine5/verify-host.sh
sudo tailscale status
sudo tailscale serve status
~~~

A healthy database and broker alone do not indicate a working PMS route. If the VM is staged privately, confirm that the operator has selected the team tailnet, verify the name and tag, then run `sudo bash /opt/machine5/up.sh`. Confirm connectivity from an authorized CP backend and complete the application checks above.

## Startup and recovery

The manual [start workflow](../../.github/workflows/machine5-start.yml) requires main, an AWS [GitHub OIDC trust](https://docs.github.com/en/actions/how-tos/secure-your-work/security-harden-deployments/oidc-in-aws) restricted to `repo:Sys-Arch-Des/Customer-Portal:ref:refs/heads/main` and audience `sts.amazonaws.com`, and [start-only permissions](start-role-policy.json) with both placeholders replaced. Set repository variables `MACHINE5_START_ROLE_ARN` and `MACHINE5_INSTANCE_ID`. It checks EC2 health only. Confirm Tailscale, containers, consumer lag and an authenticated round trip after startup.

Before stopping, drain writes and reconcile open payments. To withdraw the route use `sudo tailscale serve --tcp=9094 off`. Stop EC2 to pause compute charges. Storage still costs money. The root volume and Docker data are deleted on termination. Verify backups before deleting or replacing the stack. Never run `down -v` against deployed data.

## Tests

Run `bash deploy/machine5/test-infra.sh` on a disposable Linux Docker host or use the path-filtered CI workflow. It uses a new temporary project and volumes, generates independent secrets, recreates both containers and checks a TLS/SCRAM round trip and a forbidden write. It does not enroll a device or call AWS.
