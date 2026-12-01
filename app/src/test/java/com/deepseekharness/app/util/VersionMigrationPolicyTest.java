package com.deepseekharness.app.util;

import static org.junit.Assert.*;
import org.junit.Test;

public class VersionMigrationPolicyTest {
  @Test
  public void onlyOwnedFinishedVerifiedExportsCanBeHandedOff() {
    assertTrue(VersionMigrationPolicy.ready("mine", "mine", false, "COMPLETE", "", true));
    assertTrue(
        VersionMigrationPolicy.ready(
            "mine", "mine", false, "DATA_SAVED_PLUGIN_WARNINGS", "", true));
    assertFalse(VersionMigrationPolicy.ready("mine", "other", false, "COMPLETE", "", true));
    assertFalse(VersionMigrationPolicy.ready("", "", false, "COMPLETE", "", true));
    assertFalse(VersionMigrationPolicy.ready("mine", "mine", true, "COMPLETE", "", true));
    assertFalse(VersionMigrationPolicy.ready("mine", "mine", false, "COMPLETE", "FAILED", true));
    assertFalse(VersionMigrationPolicy.ready("mine", "mine", false, "COMPLETE", "", false));
    for (String result :
        new String[] {"PARTIAL_RESCUE", "BEST_EFFORT_RESCUE", "WRITTEN_UNVERIFIED", ""})
      assertFalse(VersionMigrationPolicy.ready("mine", "mine", false, result, "", true));
  }

  @Test
  public void onlyKnownOtherPackageIdentitiesAreOffered() {
    for (String target :
        new String[] {
          "dsh.android.client",
          "dsh.android.client.SunsetRNE",
          "dsh.android.client.debug",
          "dsh.android.client.SunsetDev",
          "dsh.android.client.rebirth",
          "io.github.sunsetrne.dsha",
          "io.github.sunsetrne.dsha.dev"
        }) assertTrue(target, VersionMigrationPolicy.allowedPackage(target, "self"));
    for (String target :
        new String[] {
          "dsh.android.client.evil",
          "dsh.android.client.test",
          "io.github.sunsetrne.dsha.SunsetRNE",
          "dsh.android.clientevil",
          "com.other.app",
          "",
          "dsh.android.client.dev.extra"
        }) assertFalse(target, VersionMigrationPolicy.allowedPackage(target, "self"));
    assertFalse(VersionMigrationPolicy.allowedPackage(null, "self"));
    assertFalse(VersionMigrationPolicy.allowedPackage("dsh.android.client", "dsh.android.client"));
  }
}
