#!/bin/sh
# Deallocate this VM (stops compute billing). Skipped if /etc/machine4/keep-running exists.
# Uses the VM's managed identity (role: Virtual Machine Contributor on this VM only).
# Installed on the VM as /usr/local/bin/self-deallocate.
[ -f /etc/machine4/keep-running ] && { logger "self-deallocate: skipped (keep-running)"; exit 0; }
META=http://169.254.169.254/metadata
ID=$(curl -s -H Metadata:true "$META/instance/compute/resourceId?api-version=2021-02-01&format=text")
TOKEN=$(curl -s -H Metadata:true "$META/identity/oauth2/token?api-version=2018-02-01&resource=https://management.azure.com/" | jq -r .access_token)
logger "self-deallocate: deallocating $ID"
curl -s -o /dev/null -w "%{http_code}\n" -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Length: 0" \
  "https://management.azure.com${ID}/deallocate?api-version=2024-07-01"
