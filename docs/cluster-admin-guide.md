# Several Helix servers with one scheduler: administrator guide

With this setup, several Helix servers share one schedule store. Each scheduled run then runs on exactly one of them, and when a server stops, the others take over its runs. Schedules can be made, changed and listed on every server. You no longer have to pause the scheduler on all servers but one.

It is off by default. A server whose `quartz.properties` keeps `org.quartz.jobStore.isClustered = false` works as before, with a schedule store of its own.

## What you need

| | |
|---|---|
| **One repository for all servers** | Required. A run reads its report or pipeline from the repository, runs as the schedule's owner (users and roles live in the repository), and writes its output there. Use Oak with `oak.store=document` on one database, and give each server its own `oak.clusterId` (see the repository's administrator guide). Separate repositories are not supported. |
| **One schedule database for all servers** | PostgreSQL, MySQL, Oracle or SQL Server. The bundled H2 and HSQLDB files can't be shared, and a server refuses them at start-up when clustering is on. The schedule tables and the repository tables can be on one database server, in separate databases or schemas. |
| **Synchronised clocks** | Set every server's time from a time server (NTP). Each server compares its clock with the database's. Over 5 seconds it logs a warning and shows one on the Admin page. Over the check-in interval (7.5 s) it stops picking up runs until its clock is right again. |
| **The same scheduler plugin on every server** | When versions differ, only the servers on the newest version pick up runs. The others wait and say why in the log and on the Admin page. |
| **The same seal keys on every server** | Copy `pentaho-solutions/system/helix-sso/record.key` and `pentaho-solutions/system/pipelines/record.key` from one server to all others before starting them. Records sealed by one server are read by all servers (SSO users and access tokens; recipients of failure emails for scheduled pipelines). A server with another key ignores those records. Keep the files readable by the server's account only. |
| **A load balancer with sticky sessions** | Every server serves the pages and the API itself, with its own sessions. Send each user's requests to the same server (session affinity). |

Treat the schedule database like the repository database: it needs its own database account, should be reachable only from the Helix servers, and needs backups.

## Settings

### 1. The database connection (`tomcat/webapps/pentaho/META-INF/context.xml`)

Point `jdbc/Quartz` at the shared database on every server. Example for PostgreSQL:

```xml
<Resource name="jdbc/Quartz" auth="Container" type="javax.sql.DataSource"
    factory="org.pentaho.di.core.database.util.DecryptingDataSourceFactory"
    maxActive="20" minIdle="0" maxIdle="5" initialSize="0" maxWait="10000"
    username="helix_scheduler" password="<encrypted password>"
    testOnBorrow="true" validationQuery="select 1"
    driverClassName="org.postgresql.Driver"
    url="jdbc:postgresql://db.example.com:5432/helix_quartz"/>
```

Make the tables once with the script for your database (`create_quartz_postgresql.sql` and its siblings in the server's `data` folder). The servers add their own tables (`QRTZ6_HELIX_*`) and Quartz's lock rows at start-up when they are missing.

### 2. The scheduler (`pentaho-solutions/system/scheduler-plugin/quartz/quartz.properties`)

These settings are the same on every server:

```properties
org.quartz.scheduler.instanceName = PentahoQuartzScheduler
org.quartz.jobStore.isClustered = true
org.quartz.jobStore.clusterCheckinInterval = 7500
org.quartz.jobStore.acquireTriggersWithinLock = true
org.quartz.jobStore.tablePrefix = QRTZ6_
# match your database:
org.quartz.jobStore.driverDelegateClass = org.quartz.impl.jdbcjobstore.PostgreSQLDelegate
```

Per server:

```properties
# AUTO gives each server its own id (host, process and start time). Or set a fixed id, different on each server.
org.quartz.scheduler.instanceId = AUTO
# false: this server makes, changes and lists schedules, but never runs them. Default true.
scheduler.runSchedules = true
```

The `driverDelegateClass` values are:

| Database | Value |
|---|---|
| PostgreSQL | `org.quartz.impl.jdbcjobstore.PostgreSQLDelegate` |
| MySQL | `org.quartz.impl.jdbcjobstore.StdJDBCDelegate` |
| Oracle | `org.pentaho.platform.scheduler2.quartz.OracleCharBooleanDelegate` (ojdbc17 and later), else `org.quartz.impl.jdbcjobstore.oracle.OracleDelegate` |
| SQL Server | `org.quartz.impl.jdbcjobstore.MSSQLDelegate` |

At start-up, a server refuses three things: an embedded database, the shipped instance id `1`, and an instance id that another server is already using (a copied settings file). The log says which one it found.

**Which servers run schedules.** By default, every server runs them and shares the work. To keep some servers for people only, set `scheduler.runSchedules = false` on those servers. When every server shares one copy of `quartz.properties`, start them with the JVM option `-Dhelix.scheduler.runSchedules=false` instead; the option wins over the file. Keep at least two servers that run schedules, so that one can take over from the other.

**How many threads.** Each server runs up to `org.quartz.threadPool.threadCount` runs at a time (10 by default). Size it so that the servers that run schedules, together, have this many threads or more:

> schedules due at the same time × run time in seconds ÷ acceptable lateness in seconds

Measured on PostgreSQL 16 with three servers of 10 threads each:
- 60 schedules due together started 0.12 s late (median) and 0.33 s late at the 95th percentile.
- 1,000 runs of 0.1 s each, all due together, were about 4 s late (median) and 10 s late at the 95th percentile.

## What changes for people

- **Schedules page.** Unchanged on every server. A schedule's **History** lists the last 30 days, and for each due time shows:
  - whether it ran, was skipped, was missed or was interrupted;
  - which server ran it.
- **Overlapping runs.** A schedule never runs twice at once. A due time that comes while the previous run is still going, on any server, is skipped, not queued.
- **Pause and Resume.** The scheduler's Pause and Resume apply to every server within 5 seconds. A pause outlasts restarts until someone resumes. After Resume, each schedule runs at most once to catch up.
- **A server that stops in the middle of a run.** Another server runs it again, unless it had in fact finished. The history shows "Interrupted, then run again on another server". If a cut-off run doesn't run again (for example, because its schedule was deleted), the schedule's failure email goes out once, about 5 minutes later.
- **Admin page.** The **Scheduler cluster** box shows this server's warnings:
  - its clock is off;
  - another server runs a different scheduler version;
  - the scheduler is paused for all servers;
  - this server is set not to run schedules.
- **Audit and log.** Every run's audit line names the server that ran it (`server=<instanceId>`).
- **Scheduled pipelines handed to Tray workers.** The same due time can't start a second Tray run, even when it runs again on another server. The failure email goes to the schedule's recipients whichever server records the end.
- **SSO users.** A schedule runs as its owner on any server, also when the owner signed in on another server a minute ago.

## Studio background runs: the run queue

Studio analyses, reports and dashboards run in the background through a run queue in the schedule database (CWBA-612). Classic reports and transformations don't use it, and pipelines go to Tray as before. The queue works on one server or several:

- **Where a run runs.** The server whose scheduler fires the run doesn't run it. It puts the run in the queue, and the least busy server takes it, counting the runs each server has going against its slots. Every server's dispatcher looks at the queue every 2 seconds, and at once when a run is queued or ends on that server.
- **Per person.** One person has at most `scheduler.per-person-background-runs` runs going at a time **across all servers** (default 2). Their other runs wait in the queue; other people's runs go ahead of them.
- **Per server.** A server runs at most `scheduler.queue.runs-per-server` queued runs at once (default 4). These run on the queue's own threads, not on Quartz's.
- **Order.** First in, first out by due time. No priorities.
- **One at a time per schedule.** A schedule's next due time waits in the queue while its previous run is still going.
- **A server that stops.** Its queued runs in progress go back in the queue after 30 seconds without a heartbeat, and run again on another server, unless the run had already finished. The history shows where it was cut off. After 3 cut-offs, the run counts as failed.
- **Paused or held servers** (cluster pause, clock or version hold, `helix.scheduler.runSchedules=false`) take no runs from the queue, and the others don't count them as free.
- **The person who owns the schedule.** A queued run runs as the schedule's owner, as every run does. If the owner was deleted or lost the right to run it, the run fails as it would have without the queue.
- **Deleting a schedule** drops its runs that are still waiting.
- **What people see.** A waiting run shows in the schedule's history as *Queued*, with why: "you already have N runs going" (`owner:N`) or "waiting for a free server".

Both settings go in `pentaho-solutions/system/pentaho.xml`:

```xml
<scheduler.per-person-background-runs>2</scheduler.per-person-background-runs>
<scheduler.queue.runs-per-server>4</scheduler.queue.runs-per-server>
```

The queue keeps its rows in `<prefix>HELIX_RUN_QUEUE` and the servers' heartbeats in `<prefix>HELIX_RUN_SERVERS`. The scheduler creates both tables when they are missing. Finished rows are deleted after 7 days. A waiting row holds the run's own data (the schedule's job and trigger data, in the JSON format of `schedule-data-json.md`), and that data is removed when the run ends.

If the queue can't be used (for example, the database account can't create its tables), each server limits Studio runs per person on its own, as before, and the log says so.

## Setting it up

### New installation

1. Create the schedule database and its tables, and the shared repository database.
2. On every server:
   - set `jdbc/Quartz`, `jdbc/jackrabbit` and the Oak settings (`oak.store=document`, its own `oak.clusterId`);
   - set `quartz.properties` as shown above;
   - copy the two `record.key` files from the first server.
3. Start the first server. Wait until it has started, then start the others one at a time.
4. On the Admin page of each server, check that the **Scheduler cluster** box shows no warning.

### Existing servers with schedules on one server only (the usual setup until now)

If every schedule was made on one server and the others were paused, nothing needs merging:

1. Move that server's schedule store to the shared database, if it is still on the bundled file (export and import the schedules, or copy the `QRTZ6_*` tables).
2. Set up every server as for a new installation, pointing at that database.
3. Start the servers. You no longer need to pause any of them.

### Existing servers with schedules on several servers: the merge tool

The merge tool copies every server's schedules into the shared store and drops duplicates. Two schedules count as the same when all five of these match:
- owner;
- input file;
- trigger: the recurrence (for a cron schedule, its expression and time zone, not the time it was saved) and the end time;
- output folder;
- parameters.

It keeps the copy from the first server listed, and reports every copy it dropped together with the server that copy came from. It doesn't sign in to Helix and runs nothing. It copies the stored schedules as they are, so each schedule keeps its owner, the user it runs as, its id, parameters, next run time and paused state. It only reads the source stores and never changes them. Run history stays in each source store.

1. **Stop all servers**, or at least stop them from running schedules, so that the stores don't change during the merge.
2. **Write a configuration file**, for example `merge.properties`, readable by its owner only (it holds database passwords):

   ```properties
   # the order decides which copy of a duplicate is kept
   sources = server1, server2, server3
   source.server1.url = jdbc:postgresql://db1.example.com/quartz
   source.server1.user = ...
   source.server1.password = ...
   source.server2.url = jdbc:postgresql://db2.example.com/quartz
   source.server2.user = ...
   source.server2.password = ...
   source.server3.url = jdbc:postgresql://db3.example.com/quartz
   source.server3.user = ...
   source.server3.password = ...
   target.url = jdbc:postgresql://db.example.com/helix_quartz
   target.user = ...
   target.password = ...
   # optional, for all stores or per store (source.NAME.x, target.x):
   driverDelegateClass = org.quartz.impl.jdbcjobstore.PostgreSQLDelegate
   tablePrefix = QRTZ6_
   instanceName = PentahoQuartzScheduler
   ```

   A source on the bundled H2 file is read with `url = jdbc:h2:<path to pentaho-solutions>/quartz/quartz` while its server is stopped.

3. **Do a dry run.** It changes nothing. From one server's installation folder:

   ```sh
   java -cp "tomcat/webapps/pentaho/WEB-INF/lib/*:pentaho-solutions/system/scheduler-plugin/lib/*:tomcat/lib/*" \
     org.pentaho.platform.scheduler2.quartz.merge.ScheduleStoreMerge --config merge.properties --report merge-dry-run.txt
   ```

   The report lists four things:
   - the schedules it would copy;
   - every dropped duplicate, with its server and the copy it matched (`server2  owner suzy  "Sales daily"  …  same as … from server1`);
   - schedules it can't copy (for example, a different schedule with an id that is already taken);
   - warnings.

   Read it with the schedule owners if anything is unclear.

4. **Apply the merge.** Run the same command with `--apply` added. The target must be empty. If it already holds schedules, the tool refuses (exit code 2) unless you add `--into-existing`. With that option, the target's schedules count as kept first and are never changed. If a run stops partway, fix the cause and run it again with `--into-existing`: the schedules already copied then count as duplicates.

5. **Point every server at the shared store** (`jdbc/Quartz` and `quartz.properties` as above), then start the servers. Don't start a server on its old store again, or it keeps running its own copies of the schedules.

Exit codes: `0` done, `1` error (the report says which), `2` refused because the target already has schedules.

## Upgrading

Upgrade one server at a time. While versions differ, the upgraded servers run the schedules and the others wait (the Admin page says so). Once every server runs the new version, all of them pick up runs again. Don't downgrade a single server while the others stay on the newer version.

## Operations

- **Taking a server out.** Stop it normally. Its runs in progress are run again on another server within about 15 to 20 seconds of its last check-in.
- **Backups.** Back up the schedule database together with the repository database.
- **Monitoring.** Watch the log and the Admin page for the clock and version warnings, and for a cluster pause that someone forgot to lift.
- **Turning clustering off again.** Set `isClustered = false` and give each server a store of its own. A single server can keep the shared store.
