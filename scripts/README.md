# Failure demonstrations · M2-52

From the repository root with Docker running, JDK 21, Maven, Python 3 and Bash, run
`bash scripts/failure-demo.sh` for the complete local rehearsal. Pass one name to isolate a case.
Allow a few minutes for Testcontainers. The command exits nonzero on missing, skipped or failed evidence.

| Argument | What to demonstrate | Expected observation |
| --- | --- | --- |
| login | Repeated Identity failures, then healthy probes | Circuit opens, rejects quickly and closes after recovery |
| gateway | No service instance in discovery | 503 |
| limit | Exceed a client's window | 429 and Retry-After |
| kafka | Delay partner reply | Same business key and correlation ID, new delivery |
| rating | Stop the consumer that owns the partition | A second instance serves the next page |
| reconcile | Lose the PP-04 answer after acceptance | Lookup settles the order without a second refund |

Keep the summary with its commit and UTC time. Each PASS line names a Surefire test.
For a failure, inspect the module's target/surefire-reports locally before sharing a redacted excerpt.
The runner uses isolated JVM fixtures and Testcontainers. Their lifecycle closes the simulated peers
and containers. It does not change a running Compose project, shared broker, or sandbox account.
Maven build outputs and local image caches remain available.

For the shared rehearsal after #71, record the actual machine, instance IDs, status before the fault,
observed response and recovery evidence per case. Restore the original replica count and routing,
verify health and registration and repeat a healthy request before moving on. Never stop shared
instances without coordinating the test window. Local results alone do not establish deployed failover.
