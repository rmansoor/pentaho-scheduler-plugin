/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */
package org.pentaho.platform.scheduler2.quartz;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;

import org.quartz.JobDetail;
import org.quartz.TriggerKey;
import org.quartz.impl.jdbcjobstore.DailyTimeIntervalTriggerPersistenceDelegate;
import org.quartz.spi.OperableTrigger;

/** {@link DailyTimeIntervalTriggerPersistenceDelegate} that stores its boolean properties as '1'/'0'. */
public class OracleCharBooleanDailyTimeIntervalDelegate extends DailyTimeIntervalTriggerPersistenceDelegate {

  @Override
  public int insertExtendedTriggerProperties( Connection conn, OperableTrigger trigger, String state,
                                              JobDetail jobDetail ) throws SQLException, IOException {
    return OracleCharBooleanTriggerProperties.insert( conn, trigger, getTriggerProperties( trigger ), tablePrefix,
      schedNameLiteral );
  }

  @Override
  public int updateExtendedTriggerProperties( Connection conn, OperableTrigger trigger, String state,
                                              JobDetail jobDetail ) throws SQLException, IOException {
    return OracleCharBooleanTriggerProperties.update( conn, trigger, getTriggerProperties( trigger ), tablePrefix,
      schedNameLiteral );
  }

  @Override
  public TriggerPropertyBundle loadExtendedTriggerProperties( Connection conn, TriggerKey triggerKey )
    throws SQLException {
    return OracleCharBooleanTriggerProperties.load( conn, triggerKey, tablePrefix, schedNameLiteral,
      this::getTriggerPropertyBundle );
  }
}
