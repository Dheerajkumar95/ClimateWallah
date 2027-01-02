# Monitoring

Prepared and tested, **not installed on any server**.

* Start every service with the additional profile `monitoring`. Numbers are then available at `127.0.0.1:<service port + 1000>/actuator/prometheus`. The gateway never forwards this address. Without the profile the port does not exist. The job worker uses `CW_JOB_METRICS_PORT`.
* `prometheus.yml`, `alerts.yml` and `alertmanager.example.yml` are complete examples for one server. Who receives the alerts is a decision of the owner.
* `/readyz` answers 503 while a service cannot use its database. `/livez` reports the process only, so an outage of the database does not start a restart loop.
* Each request writes one log line with method, route pattern, status, duration and request ID. Addresses, names, bodies and query texts are not logged. The same ID is sent to the identity service.

| Alert | First step |
|---|---|
| ServiceDown | Read the last log lines of the service, then restart it |
| DatabaseDown | Check MongoDB and its disk. The services continue on their own when it is back |
| ServerErrors, SlowRequests | Search the log for the status and the route, then follow the request ID |
| MemoryNearlyFull | Look for a large upload or export at that time. Restart if it stays full |
| DiskNearlyFull | Remove old logs and old backup copies. Never delete database files |
| IdentityUnreachable | Check the identity service. Nobody can use a signed-in page until it answers |
| LoginAttack | One address is limited automatically. Block it at the web server if it continues |
| BackgroundCheckFailed | Search the log for the task name |
| PaymentsNeedDecision | Compare the order or payout with the provider before any change |
| MailNotDelivered | Check the mail account and its password |
| WorkerSilent, JobsNeedAttention | Check RabbitMQ, then the worker. A dead job is repeated only by an operator |

Test the rules with `promtool test rules alerts_test.yml`.
