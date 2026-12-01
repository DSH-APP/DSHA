package com.deepseekharness.app.ui;

import static org.junit.Assert.*;

import android.app.Application;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

@RunWith(NativeFileShareTest.NoApkRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
public class VersionMigrationIntentsTest {
  private final Uri archive = Uri.parse("content://media/external/downloads/42");

  @Test
  public void everyEligibleVariantRemainsSelectableWithExactReadOnlyHandoff() {
    var app = org.robolectric.RuntimeEnvironment.getApplication();
    org.robolectric.shadows.ShadowPackageManager pm =
        org.robolectric.shadow.api.Shadow.extract(app.getPackageManager());
    Intent query = new Intent(Intent.ACTION_SEND).setType("application/gzip");
    java.util.List<android.content.pm.ResolveInfo> resolved = new java.util.ArrayList<>();
    for (String pkg :
        new String[] {
          "dsh.android.client",
          "dsh.android.client.SunsetRNE",
          "dsh.android.client.SunsetDev",
          "dsh.android.client.debug",
          "dsh.android.client.rebirth",
          "other.app"
        }) {
      var match = new android.content.pm.ResolveInfo();
      match.activityInfo = new android.content.pm.ActivityInfo();
      match.activityInfo.packageName = pkg;
      match.activityInfo.name = "com.deepseekharness.app.ui.VersionMigrationActivity";
      match.activityInfo.enabled = true;
      match.activityInfo.exported = true;
      match.activityInfo.applicationInfo = new android.content.pm.ApplicationInfo();
      match.activityInfo.applicationInfo.enabled = true;
      resolved.add(match);
    }
    pm.addResolveInfoForIntent(query, resolved);
    var targets = VersionMigrationIntents.targets(app, archive, null);
    assertEquals(5, targets.size());
    for (Intent intent : targets) {
      assertNotEquals("other.app", intent.getComponent().getPackageName());
      assertEquals(archive, intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class));
      assertEquals(archive, intent.getClipData().getItemAt(0).getUri());
      assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.getFlags());
    }
    assertEquals(
        1, VersionMigrationIntents.targets(app, archive, "dsh.android.client.rebirth").size());
  }

  @Test
  public void acceptsOneContentStreamAndForwardsOnlyThatReadGrant() {
    Intent input =
        new Intent(Intent.ACTION_SEND)
            .setType("application/gzip")
            .putExtra(Intent.EXTRA_STREAM, archive);
    input.setClipData(ClipData.newRawUri("backup", archive));
    input.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    assertEquals(archive, VersionMigrationIntents.input(input));
    Intent forwarded =
        VersionMigrationIntents.restore(
            org.robolectric.RuntimeEnvironment.getApplication(), archive);
    assertEquals(NativeDataActivity.class.getName(), forwarded.getComponent().getClassName());
    assertEquals("restore", forwarded.getStringExtra("data_mode"));
    assertEquals(archive.toString(), forwarded.getStringExtra("restore_uri"));
    assertEquals(archive, forwarded.getClipData().getItemAt(0).getUri());
    assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, forwarded.getFlags());
  }

  @Test
  public void rejectsAmbiguousMultipleMissingFilesystemAndNetworkInputs() {
    Intent noGrant = new Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, archive);
    noGrant.setClipData(ClipData.newRawUri("backup", archive));
    assertNull(VersionMigrationIntents.input(noGrant));
    for (String privateUri :
        new String[] {
          "content://dsh.android.client.documents/root/keys",
          "content://dsh.android.client.updates/saved_updates/secrets",
          "content://media/external/images/media/42"
        }) {
      Intent foreign =
          new Intent(Intent.ACTION_SEND)
              .putExtra(Intent.EXTRA_STREAM, Uri.parse(privateUri))
              .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
      foreign.setClipData(ClipData.newRawUri("backup", Uri.parse(privateUri)));
      assertNull(VersionMigrationIntents.input(foreign));
    }
    for (String value :
        new String[] {"file:///sdcard/key", "https://example.org/backup", "content:missing"}) {
      assertNull(
          VersionMigrationIntents.input(new Intent(Intent.ACTION_VIEW).setData(Uri.parse(value))));
    }
    assertNull(VersionMigrationIntents.input(new Intent(Intent.ACTION_SEND)));
    assertNull(VersionMigrationIntents.input(new Intent(Intent.ACTION_SEND_MULTIPLE)));
    assertNull(
        VersionMigrationIntents.input(
            new Intent(Intent.ACTION_SEND)
                .putExtra(Intent.EXTRA_STREAM, archive)
                .setData(Uri.parse("content://other/file"))));
    ClipData clips = ClipData.newRawUri("backup", archive);
    clips.addItem(new ClipData.Item(Uri.parse("content://other/file")));
    Intent multiple = new Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, archive);
    multiple.setClipData(clips);
    assertNull(VersionMigrationIntents.input(multiple));
    assertThrows(
        IllegalArgumentException.class,
        () -> VersionMigrationIntents.restore(new Application(), Uri.parse("file:///private")));
  }

  @Test
  public void targetPolicyExcludesSelfAndLookalikePackages() {
    assertTrue(
        VersionMigrationIntents.allowedPackage(
            "dsh.android.client.SunsetDev", "io.github.sunsetrne.dsha"));
    assertTrue(
        VersionMigrationIntents.allowedPackage("io.github.sunsetrne.dsha", "dsh.android.client"));
    assertTrue(
        VersionMigrationIntents.allowedPackage("dsh.android.client.rebirth", "dsh.android.client"));
    for (String target :
        new String[] {
          "dsh.android.client", "dsh.android.client.evil", "dsh.android.clientevil", "com.other.app"
        }) {
      assertFalse(VersionMigrationIntents.allowedPackage(target, "dsh.android.client"));
    }
  }
}
