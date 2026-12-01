package com.deepseekharness.app.ui;

import android.content.ClipData;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import com.deepseekharness.app.util.VersionMigrationPolicy;
import java.util.ArrayList;
import java.util.HashSet;

/** 只转交一个 content URI；所有恢复写入仍需原生预检和确认。 */
public final class VersionMigrationIntents {
  public static final String REQUEST = "com.deepseekharness.app.action.MIGRATE_DATA";
  public static final String RECIPIENT = "migration_recipient";
  private static final String ACTIVITY = "com.deepseekharness.app.ui.VersionMigrationActivity";

  private VersionMigrationIntents() {}

  static boolean allowedPackage(String target, String self) {
    return VersionMigrationPolicy.allowedPackage(target, self);
  }

  static boolean content(Uri uri) {
    return uri != null
        && "content".equals(uri.getScheme())
        && uri.getAuthority() != null
        && !uri.getAuthority().isEmpty();
  }

  static Uri input(Intent intent) {
    if (intent == null) return null;
    try {
      String action = intent.getAction();
      if (!Intent.ACTION_SEND.equals(action) && !Intent.ACTION_VIEW.equals(action)) return null;
      Uri stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
      Uri uri = Intent.ACTION_VIEW.equals(action) ? intent.getData() : stream;
      if (!content(uri)
          || !"media".equals(uri.getAuthority())
          || !uri.getPath().matches("/(?:external|external_primary)/downloads/[0-9]+")
          || uri.getQuery() != null
          || uri.getFragment() != null
          || (intent.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0) return null;
      if (stream != null && !stream.equals(uri)) return null;
      if (intent.getData() != null && !intent.getData().equals(uri)) return null;
      ClipData clip = intent.getClipData();
      if (clip == null || clip.getItemCount() != 1 || !uri.equals(clip.getItemAt(0).getUri()))
        return null;
      return uri;
    } catch (RuntimeException malformed) {
      return null;
    }
  }

  static Intent restore(Context context, Uri uri) {
    if (!content(uri)) throw new IllegalArgumentException("MIGRATION_CONTENT_REQUIRED");
    Intent intent =
        new Intent(context, NativeDataActivity.class)
            .putExtra("data_mode", "restore")
            .putExtra("restore_uri", uri.toString())
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    intent.setClipData(ClipData.newRawUri("DSHA backup", uri));
    return intent;
  }

  /** 仅列出支持迁移协议的其他 DSHA 安装身份，由原生完整列表明确选择。 */
  static java.util.List<Intent> targets(Context context, Uri archive, String recipient) {
    Intent probe = new Intent(archive == null ? REQUEST : Intent.ACTION_SEND);
    if (archive != null) {
      if (!content(archive)) throw new IllegalArgumentException("MIGRATION_CONTENT_REQUIRED");
      probe.setType("application/gzip");
      probe.putExtra(Intent.EXTRA_STREAM, archive).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
      probe.setClipData(ClipData.newRawUri("DSHA backup", archive));
    } else probe.putExtra(RECIPIENT, context.getPackageName());
    ArrayList<Intent> targets = new ArrayList<>();
    HashSet<String> seen = new HashSet<>();
    for (var resolved :
        context
            .getPackageManager()
            .queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY)) {
      var info = resolved.activityInfo;
      if (info == null
          || !info.enabled
          || !info.exported
          || info.applicationInfo == null
          || !info.applicationInfo.enabled
          || !ACTIVITY.equals(info.name)
          || !allowedPackage(info.packageName, context.getPackageName())
          || recipient != null && !recipient.equals(info.packageName)
          || !seen.add(info.packageName)) continue;
      targets.add(new Intent(probe).setComponent(new ComponentName(info.packageName, info.name)));
    }
    return targets;
  }
}
