# Shared PMS contract

[Download the signed RoomScanner Shared PMS contract v0.3.3](RoomScanner-Shared-PMS-Contract-v0.3.3-signed.pdf)

Use the downloaded PDF to view the filled contact and approval fields on pages 24–25. Section 18 records all five approvals and both providers’ D-09 and D-16 confirmations. The document revision is **v0.3.3**. The Kafka envelope still uses `contractVersion: "1.0"`.

Team 14 operates Machine 5 on AWS in Mumbai. Squad 1 maintains the PMS software. For Joint, use `machine5:9096` over Tailscale with the credentials issued for your own platform. Ports 9094 and 9095 are separate environments. Team 13 continues to use the direct Squad 7 route.

## Joint checkpoints

The dates below are in Vietnam time. Record message IDs, outcomes and owners in the linked issues. The [Bangkok read-only probe](https://github.com/Sys-Arch-Des/Customer-Portal/issues/61#issuecomment-8177483564) predates sign-off. Repeat T01 with both providers and label the T02 mock separately.

| January 2027 | Cases in §§13 and 15 | Evidence |
| --- | --- | --- |
| 1 Jan | T01–T04 and T15. Publish and find rooms, test references, entitlement, stale updates and own-squad exclusion. | [Search #61](https://github.com/Sys-Arch-Des/Customer-Portal/issues/61) |
| 3 Jan | T05–T10, T14, T16 and T17. Check booking, recovery, rules and full refunds. Team 9 grants access separately to Team 14 CP for T14 and Squad 1 CP for T17. | [Booking #67](https://github.com/Sys-Arch-Des/Customer-Portal/issues/67) |
| 7 Jan | T11–T13. Verify attributed reviews, single-CP grant removal and outage handling. | [Reviews #73](https://github.com/Sys-Arch-Des/Customer-Portal/issues/73) and [walkthrough #74](https://github.com/Sys-Arch-Des/Customer-Portal/issues/74) |
| 8 Jan | Walk through both provider routes and record outstanding defects. | [Walkthrough #74](https://github.com/Sys-Arch-Des/Customer-Portal/issues/74) |

[Agreement record and review history #52](https://github.com/Sys-Arch-Des/Customer-Portal/issues/52) · PDF SHA-256 `ae6856d56443622a6f04d93d91d11d31f84fe8eaa51fa49c7794c3755ed0abd1`
