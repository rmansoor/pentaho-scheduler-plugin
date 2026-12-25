# Running a schedule from an external scheduler

An external scheduler, such as Airflow, Control-M, cron or a CI pipeline, can run a Helix schedule as one step of a
larger flow. It signs in with an access token and asks the server to run the schedule now (CWBA-614).

## The request

```
POST /pentaho/api/scheduler/jobs/run-now
Content-Type: application/json
Idempotency-Key: nightly-load-2026-12-22        (optional)

{"jobId": "<the schedule's id>"}
```

The schedule's id is the one the Schedules page and `GET /api/scheduler/getJobs` show.

Sign in as for any other API call. For a program, use a personal access token (made in the helix-sso plugin), sent
as the password of Basic authentication:

```
curl -u "suzy:$HELIX_TOKEN" -H 'Content-Type: application/json' \
     -H 'Idempotency-Key: nightly-load-2026-12-22' \
     -d '{"jobId":"suzy\tNightly load\t1766400000000"}' \
     https://helix.example.com/pentaho/api/scheduler/jobs/run-now
```

## Who may run a schedule

- Its owner may.
- Someone allowed to administer security may run any schedule.
- For anybody else the schedule isn't there: the answer is the same 404 as for a schedule that doesn't exist.
- A paused schedule runs, as it does with **Run now** on the Schedules page.
- A token that carries scopes must include `scheduler:run-now`. A token without scopes may do what its user may.

## A token for an external scheduler

On the console's **Access tokens** page, choose **Run schedules from another scheduler** when making the token (or send
`"scopes": ["scheduler:run-now"]` to `POST /pentaho/plugin/helix-sso/api/tokens`). Such a token may only:

- run a schedule now: `POST /api/scheduler/jobs/run-now`;
- list its user's own schedules: `GET /api/scheduler/getJobs` (or the older `GET /api/scheduler/jobs`). Even an
  administrator's token lists only the administrator's own schedules.

Any other request made with it is refused with 403.
- Without a sign-in the request is refused.

## Answers

| Status | When | Body |
|---|---|---|
| 200 | The schedule was started | `{"jobId", "result": "STARTED", "at"}` |
| 200 | The same `Idempotency-Key` was used for this schedule within the last 24 hours; it isn't started again | `{"jobId", "result": "ALREADY_STARTED", "at"}`, with `at` the first request's time |
| 400 | No `jobId`, or a key that isn't 1 to 200 visible ASCII characters | — |
| 401 | Nobody is signed in | — |
| 403 | The token's scopes don't include `scheduler:run-now` | — |
| 404 | The schedule isn't there, or isn't the caller's to run | — |
| 409 | The key was used for another schedule within the last 24 hours | — |
| 429 | Too many requests; wait the `Retry-After` seconds | — |
| 500 | The schedule couldn't be started; the key is forgotten, so the same request can be retried | — |

"Started" means the scheduler took the run. How the run ends shows on the Schedules page and in the schedule's
history, as for any other run. A Studio analysis, report or dashboard may wait in the run queue first (see
[the cluster guide](cluster-admin-guide.md)).

## Retries

Send an `Idempotency-Key` whenever the caller may retry, for example after a timeout. Every server of a cluster
knows the key: it's kept in the schedule store (`<prefix>HELIX_RUN_NOW`) for 24 hours, as hashes only. Without a
database schedule store the key is kept in the server's memory. Keys are per person, so two people's keys never
clash.

## Limits

Each person may make 60 requests a minute on each server. Requests that are refused count too. To change the
limit, set this in `pentaho-solutions/system/pentaho.xml`:

```xml
<scheduler.run-now.per-minute>60</scheduler.run-now.per-minute>
```

## Audit

Every request is recorded, whatever the answer:

- One INFO line on the logger `org.pentaho.platform.scheduler2.RunNowAudit`:
  `run-now user=suzy job=… result=STARTED token=<token id or -> scoped=<true|false> client=<address> key=<first 16 characters of the key's hash or ->`.
- One row in the audit table (`PRO_AUDIT`), with message type `run_now` and the answer as the message name.

The key itself is never recorded. To keep the log line, add this logger to `log4j2.xml` at INFO, for example in its
own file:

```xml
<Logger name="org.pentaho.platform.scheduler2.RunNowAudit" level="INFO"/>
```
