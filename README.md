# pentaho-scheduler-plugin

The current working source for pentaho-scheduler-plugin is contained in the "scheduler-plugin" branch.
There is currently a pipeline for this branch that will build all the code

**To build the project, from the root folder, execute:**

To build the project locally you check-out the following project.  Since the pipeline that builds the
"pentaho-scheduler" branches doesn't save to artifactory you need to build these in order to have the
artifacts in you local m2 repository.

**NOTE:** You should be using the "scheduler-plugin" branch for all of these projects.
pentaho-commons-gwt-modules
pentaho-platform
pentaho-scheduler-plugin

In the pentaho-platform/assemblies/pentaho-solution/pom.xml comment out the following entry

```
    <artifactItem>
      <groupId>pentaho</groupId>
      <artifactId>pentaho-scheduler-plugin</artifactId>
      <version>${project.version}</version>
      <type>zip</type>
      <outputDirectory>${prepared.plugins.directory}</outputDirectory>
    </artifactItem>
```

Build each of the above projects using ***mvn clean install -DskipTests**

**To deploy the plugin:**

1. Download the Pentaho Platforn from the following location:
https://build.orl.eng.hitachivantara.com/hosted/scheduler-plugin/latest/pentaho-server-ce-10.1.0.0-SNAPSHOT.zip
2. Unzip the assembly of the pentaho-scheduler-plugin it should create a directory called "pentaho-scheduler"
3. Expand pentaho-scheduler-plugin-10.1.0.0-SNAPSHOT.zip and drop the scheduler-plugin directory in pentaho-server/pentaho-solutions/system.
4. To test, open a browser and go to "http://localhost:8080/pentaho/plugin/scheduler-plugin/api/scheduler/getJobs" You should get an empty jobs XML tag.
5. Browse to content and exercise the scheduler.  Go to the scheduler perspective and exercise the scheduler.

At this point the server and schedules should behave as normal.

## Several servers sharing one schedule store: setup

All servers sharing a schedule store must also share **one content repository**. A schedule can run on any of the
servers, and the run reads its file (report, transformation, job) and writes its output there. With a repository
per server, a schedule created on one server fails on the others ("Cannot find input source file"). Found in the
CWBA-611 certification runs.

Edits of a schedule take turns across the servers (one lock row, `HELIX_SCHEDULE_EDIT`, in the Quartz lock table).
An edit that keeps the schedule's name changes it in place under its id. An edit of a schedule that was removed or
changed meanwhile answers `409` with `{"code": "SCHEDULE_GONE", ...}`; reload and try again.

## Several servers sharing one schedule store: sizing

With `org.quartz.jobStore.isClustered = true` (see the `[Helix]` notes in `assembly/src/main/quartz/quartz.properties`),
each server picks up to 10 due runs per trip to the database, up to 1 s early. A server's own store keeps Quartz's
defaults.

Size the thread pool from the busiest moment:

    threads (all servers together) ≈ schedules due at the same time × run time (s) ÷ acceptable lateness (s)

For example, 1,000 runs of 0.1 s due together with 5 s acceptable lateness need about 20 threads across the servers.
Measured on PostgreSQL 16 with 3 servers of 10 threads each (CWBA-611, a laptop): 60 schedules due together started
0.12 s late (median), 0.33 s at p95; 1,000 runs of 0.1 s due together started about 4 s late (median) and 10 s at p95,
because 30 threads need at least 3.3 s for them.

<!-- CWBA-1318 probe: docs-only change, do not merge -->
