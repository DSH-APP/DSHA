package com.deepseekharness.app.util;

import java.util.Set;

/** 跨安装身份迁移的目标与完成门禁；不把包名当作签名认证。 */
public final class VersionMigrationPolicy {
  private static final Set<String> PACKAGES =
      Set.of(
          "dsh.android.client",
          "dsh.android.client.SunsetRNE",
          "dsh.android.client.SunsetDev",
          "dsh.android.client.debug",
          "dsh.android.client.rebirth",
          "io.github.sunsetrne.dsha",
          "io.github.sunsetrne.dsha.test",
          "io.github.sunsetrne.dsha.dev",
          "io.github.sunsetrne.dsha.debug");

  private VersionMigrationPolicy() {}

  public static boolean allowedPackage(String target, String self) {
    if (target == null || target.equals(self)) return false;
    return PACKAGES.contains(target);
  }

  public static boolean ready(
      String owned, String current, boolean busy, String result, String error, boolean readback) {
    return owned != null
        && !owned.isEmpty()
        && owned.equals(current)
        && !busy
        && "".equals(error)
        && readback
        && ("COMPLETE".equals(result) || "DATA_SAVED_PLUGIN_WARNINGS".equals(result));
  }
}
