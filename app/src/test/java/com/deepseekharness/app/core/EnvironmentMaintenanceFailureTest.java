package com.deepseekharness.app.core;

import static org.junit.Assert.*;
import android.content.Context;
import com.deepseekharness.app.backup.BackupLimits;
import java.io.IOException;
import java.lang.reflect.Method;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

/** 只验证维护错误到安全诊断记录器的接线，不执行真实环境重建。 */
@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = 34,
    manifest = Config.NONE,
    application = android.app.Application.class,
    shadows = EnvironmentMaintenanceFailureTest.Log.class)
public final class EnvironmentMaintenanceFailureTest {
  @Implements(value = DiagnosticLog.class, isInAndroidSdk = false)
  public static class Log {
    static String stage, summary;
    static boolean failWrite;

    @Implementation
    protected static void record(Context context, String event, String message) {
      stage = event;
      summary = message;
      if (failWrite) throw new IllegalStateException("synthetic log failure");
    }
  }

  private static void record(String stage, Throwable failure) throws Exception {
    Method method;
    try {
      method =
          EnvironmentMaintenance.class.getDeclaredMethod(
              "recordMaintenanceFailure", Context.class, String.class, Throwable.class);
    } catch (NoSuchMethodException missing) {
      throw new AssertionError("MAINTENANCE_FAILURE_RECORDING_NOT_CONNECTED", missing);
    }
    method.setAccessible(true);
    method.invoke(null, RuntimeEnvironment.getApplication(), stage, failure);
  }

  private static IOException limit() {
    try {
      BackupLimits.add(10, 5, 12);
      throw new AssertionError("Expected archive limit");
    } catch (IOException expected) {
      return expected;
    }
  }

  @Test
  public void rebuildFailureRecordsSafeQuantitiesAndTheFixedStage() throws Exception {
    Log.failWrite = false;
    record("REBUILD_FAILURE", limit());
    assertEquals("REBUILD_FAILURE", Log.stage);
    assertTrue(Log.summary, Log.summary.contains("limitMaximum=12"));
    assertTrue(Log.summary, Log.summary.contains("limitExcess=3"));
  }

  @Test
  public void preflightDiagnosticRecordDoesNotReadPrivateExceptionMessage() throws Exception {
    Log.failWrite = false;
    IOException failure =
        new IOException("private token=synthetic", limit()) {
          @Override
          public String getMessage() {
            throw new AssertionError("Must not read exception message");
          }
        };
    record("REBUILD_PREFLIGHT_FAILURE", failure);
    assertEquals("REBUILD_PREFLIGHT_FAILURE", Log.stage);
    assertTrue(Log.summary.contains("limitMaximum=12"));
    assertFalse(Log.summary.contains("synthetic"));
    assertFalse(Log.summary.contains("token="));
  }

  @Test
  public void logFailureDoesNotReplaceTheOriginalOperationFailure() throws Exception {
    IOException failure = limit();
    Log.failWrite = true;
    try {
      record("REBUILD_FAILURE", failure);
      assertEquals("ARCHIVE_LIMIT", failure.getMessage());
      assertNull(failure.getCause());
    } finally {
      Log.failWrite = false;
    }
  }
}
