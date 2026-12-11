# Machine 4 · shared infrastructure (Azure)

Source of truth for what runs on `rs-sq7-machine4`. Change it here first (reviewed PR), then deploy.

| Item | Value |
|---|---|
| VM | `rs-sq7-machine4`, Standard_B2s (resize to B2ms on 2 Jan), Ubuntu 24.04, resource group `rg-roomscanner-sq7`, Malaysia West |
| Public | `roomscanner-sq7.malaysiawest.cloudapp.azure.com` (85.211.248.77). NSG allows TCP 80/443 and UDP 41641 only |
| Tailnet | `machine4` (`tag:machine4`). SSH: `ssh azureuser@machine4` (admins only) |
| Ports on the tailnet | 443 Caddy · 8080 CP Gateway · 8081 PP Gateway · 8761 CP Eureka · 8762 PP Eureka · 9094 Kafka |

## Deploy a change

```sh
az vm start -g rg-roomscanner-sq7 -n rs-sq7-machine4        # if deallocated
scp deploy/machine4/compose.yaml deploy/machine4/Caddyfile azureuser@machine4:/opt/machine4/
ssh azureuser@machine4 'cd /opt/machine4 && docker compose up -d'
```

`/opt/machine4/.env` stays on the VM only; `.env.example` lists its keys.

## Night stop and morning start

- 01:00 VN: `self-deallocate.timer` and `self-deallocate.sh` in this folder (installed as `/usr/local/bin/self-deallocate` and in `/etc/systemd/system/`).
  Skip a night: `sudo touch /etc/machine4/keep-running`.
- 08:00 VN: `.github/workflows/machine4-start.yml` (also Actions → "Start Machine 4" → Run workflow).
  Authenticates with GitHub OIDC to the managed identity `id-machine4-start`, using the custom role below, assigned at the `rs-sq7-machine4` resource scope.
  Works from `main` only.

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
