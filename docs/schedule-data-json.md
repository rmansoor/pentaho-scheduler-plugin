# Schedule data is stored as JSON

From this release, the scheduler stores each schedule's data as JSON (CWBA-613). Earlier releases used Java serialization. This covers:

- the job data: owner, input file, output target, parameters;
- trigger data;
- availability calendars.

Only these kinds of value can be stored:

- text, numbers, true/false, dates and times;
- locales and time zones;
- lists, sets and maps of these, and text arrays;
- a schedule's output target (repository folder or cloud connection);
- its availability window.

Saving a schedule with any other kind of value fails, with a message that names the kind.

## What happens at the first start

1. The scheduler's database delegate (`org.quartz.jobStore.driverDelegateClass` in `quartz.properties`) is replaced by its JSON counterpart. You keep choosing the delegate for your database as before. The known ones are:

   | Database | Delegate |
   |---|---|
   | Generic, MySQL, H2 | `StdJDBCDelegate` |
   | PostgreSQL | `PostgreSQLDelegate` |
   | HSQLDB | `HSQLDBDelegate` |
   | SQL Server | `MSSQLDelegate` |
   | Oracle | `oracle.OracleDelegate` or `OracleCharBooleanDelegate` |

   With any other delegate, the scheduler does not start and the log says why.
2. Data stored by an earlier release is converted once:
   - The conversion runs in one transaction that holds the scheduler's `TRIGGER_ACCESS` lock row. With several servers on one store, only one of them converts.
   - Before a row is rewritten, its original bytes are copied into the table `HELIX_QRTZ_SERIALIZED_BACKUP`. The scheduler creates this table if it's missing. Its columns are:
     - `TABLE_NAME`, `SCHED_NAME`, `ROW_NAME`, `ROW_GROUP`: which row the bytes came from;
     - `BYTES`: the original bytes;
     - `CONVERTED_AT`: when the row was converted.
   - The log gets one line with the counts: converted, already JSON, unreadable, empty.
3. Old data is read only for the kinds of value listed above. A row holding anything else is left as it is and named in the log by its job name and owner (never its data). That schedule doesn't run, and Quartz marks its trigger as in error. Delete it and make it again.

If the conversion fails, for example because the database account can't create the backup table:
- the scheduler still starts;
- old rows stay readable;
- the conversion is tried again at the next start.

All servers that share one scheduler store must run the same release. A server of an earlier release can't read data in JSON.

## Keep the backup table for one release

Keep `HELIX_QRTZ_SERIALIZED_BACKUP` until the next release. It is the only way back to an earlier release. After that you can drop it.

## Going back to an earlier release

Stop every server that uses the scheduler store, then run the following against the store. The statements use the default table prefix `QRTZ6_`; change it if yours differs.

```sql
-- put back the job data, trigger data and calendars the conversion rewrote
UPDATE QRTZ6_JOB_DETAILS SET JOB_DATA = (SELECT b.BYTES FROM HELIX_QRTZ_SERIALIZED_BACKUP b
  WHERE b.TABLE_NAME = 'QRTZ6_JOB_DETAILS' AND b.SCHED_NAME = QRTZ6_JOB_DETAILS.SCHED_NAME
    AND b.ROW_NAME = QRTZ6_JOB_DETAILS.JOB_NAME AND b.ROW_GROUP = QRTZ6_JOB_DETAILS.JOB_GROUP)
WHERE EXISTS (SELECT 1 FROM HELIX_QRTZ_SERIALIZED_BACKUP b
  WHERE b.TABLE_NAME = 'QRTZ6_JOB_DETAILS' AND b.SCHED_NAME = QRTZ6_JOB_DETAILS.SCHED_NAME
    AND b.ROW_NAME = QRTZ6_JOB_DETAILS.JOB_NAME AND b.ROW_GROUP = QRTZ6_JOB_DETAILS.JOB_GROUP);

UPDATE QRTZ6_TRIGGERS SET JOB_DATA = (SELECT b.BYTES FROM HELIX_QRTZ_SERIALIZED_BACKUP b
  WHERE b.TABLE_NAME = 'QRTZ6_TRIGGERS' AND b.SCHED_NAME = QRTZ6_TRIGGERS.SCHED_NAME
    AND b.ROW_NAME = QRTZ6_TRIGGERS.TRIGGER_NAME AND b.ROW_GROUP = QRTZ6_TRIGGERS.TRIGGER_GROUP)
WHERE EXISTS (SELECT 1 FROM HELIX_QRTZ_SERIALIZED_BACKUP b
  WHERE b.TABLE_NAME = 'QRTZ6_TRIGGERS' AND b.SCHED_NAME = QRTZ6_TRIGGERS.SCHED_NAME
    AND b.ROW_NAME = QRTZ6_TRIGGERS.TRIGGER_NAME AND b.ROW_GROUP = QRTZ6_TRIGGERS.TRIGGER_GROUP);

UPDATE QRTZ6_CALENDARS SET CALENDAR = (SELECT b.BYTES FROM HELIX_QRTZ_SERIALIZED_BACKUP b
  WHERE b.TABLE_NAME = 'QRTZ6_CALENDARS' AND b.SCHED_NAME = QRTZ6_CALENDARS.SCHED_NAME
    AND b.ROW_NAME = QRTZ6_CALENDARS.CALENDAR_NAME AND b.ROW_GROUP IS NULL)
WHERE EXISTS (SELECT 1 FROM HELIX_QRTZ_SERIALIZED_BACKUP b
  WHERE b.TABLE_NAME = 'QRTZ6_CALENDARS' AND b.SCHED_NAME = QRTZ6_CALENDARS.SCHED_NAME
    AND b.ROW_NAME = QRTZ6_CALENDARS.CALENDAR_NAME AND b.ROW_GROUP IS NULL);
```

What this does and doesn't cover:
- **Converted schedules** go back exactly as they were before the upgrade. If someone edited one after the upgrade, that edit is lost.
- **Schedules made after the upgrade** have no backup row and stay in JSON, which an earlier release can't read. Remove them with this release before you go back, and make them again afterwards.

  These queries list them:

  ```text
  SELECT JOB_GROUP, JOB_NAME FROM QRTZ6_JOB_DETAILS d WHERE NOT EXISTS (SELECT 1 FROM HELIX_QRTZ_SERIALIZED_BACKUP b
    WHERE b.TABLE_NAME = 'QRTZ6_JOB_DETAILS' AND b.ROW_NAME = d.JOB_NAME AND b.ROW_GROUP = d.JOB_GROUP);
  ```

Then start the earlier release.
