package com.deepseekharness.app.ui;

import static org.junit.Assert.*;
import android.app.Application;
import android.content.Intent;
import android.net.Uri;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.annotation.Config;

@RunWith(org.robolectric.RobolectricTestRunner.class)
@Config(
    sdk = 34,
    manifest = Config.NONE,
    application = VersionMigrationActivityTest.App.class,
    shadows = VersionMigrationActivityTest.UriPermissions.class)
public class VersionMigrationActivityTest {
  /** Robolectric 的 ActivityManager 默认返回放行；在系统边界显式提供允许与拒绝的夹具。 */
  @org.robolectric.annotation.Implements(
      className = "android.app.ContextImpl",
      isInAndroidSdk = false)
  public static class UriPermissions extends org.robolectric.shadows.ShadowContextImpl {
    @org.robolectric.annotation.Implementation
    protected int checkUriPermission(Uri uri, int pid, int uid, int flags) {
      return "42".equals(uri.getLastPathSegment()) && flags == Intent.FLAG_GRANT_READ_URI_PERMISSION
          ? android.content.pm.PackageManager.PERMISSION_GRANTED
          : android.content.pm.PackageManager.PERMISSION_DENIED;
    }
  }

  public static final class App extends com.deepseekharness.app.DshaApp {
    @Override
    public void onCreate() {}
  }

  @Test
  public void busyReceiverKeepsTheInputAndCompletedProbeUntilExplicitRetry() throws Exception {
    var jobs =
        com.deepseekharness.app.backup.NativeBackupJobs.get(
            org.robolectric.RuntimeEnvironment.getApplication());
    var field = jobs.getClass().getDeclaredField("state");
    field.setAccessible(true);
    Object previous = field.get(jobs);
    var constructor =
        com.deepseekharness.app.backup.NativeBackupJobs.State.class.getDeclaredConstructor(
            String.class,
            String.class,
            String.class,
            String.class,
            String.class,
            long.class,
            long.class,
            boolean.class);
    constructor.setAccessible(true);
    field.set(jobs, constructor.newInstance("other", "EXPORTING", "", "", "", 0L, 0L, true));
    Uri uri = Uri.parse("content://media/external/downloads/42");
    var controller =
        Robolectric.buildActivity(
            NativeDataActivity.class,
            new Intent().putExtra("data_mode", "restore").putExtra("restore_uri", uri.toString()));
    try {
      controller.get().setTheme(com.deepseekharness.app.R.style.Theme_DeepseekHarness);
      controller.create(new android.os.Bundle()).start().resume().visible();
      var pending =
          new androidx.lifecycle.ViewModelProvider(controller.get())
              .get(NativeDataActivity.Pending.class);
      pending.restoreProbe.setValue(new NativeDataActivity.RestoreProbe(uri, null, false, false));
      assertEquals(0, pending.restoreStep);
      assertNotNull(pending.restoreProbe.getValue());
      assertEquals(uri.toString(), pending.incomingUri);
      assertFalse(pending.protectionBusy);
      field.set(jobs, previous);
      var retry = NativeDataActivity.class.getDeclaredMethod("retryIncomingRestore");
      retry.setAccessible(true);
      retry.invoke(controller.get());
      assertEquals(1, pending.restoreStep);
      assertEquals(uri.toString(), pending.restoreUri);
      assertNull(pending.restoreProbe.getValue());
    } finally {
      field.set(jobs, previous);
      controller.pause().stop().destroy();
    }
  }

  @Test
  public void syntacticReadFlagWithoutActualUriPermissionDoesNotOpenRestore() {
    Uri uri = Uri.parse("content://media/external/downloads/99");
    Intent intent =
        new Intent(Intent.ACTION_SEND)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    intent.setClipData(android.content.ClipData.newRawUri("backup", uri));
    var controller = Robolectric.buildActivity(VersionMigrationActivity.class, intent);
    var activity = controller.create().get();
    assertNull(((ShadowActivity) Shadow.extract(activity)).getNextStartedActivity());
    assertTrue(activity.isFinishing());
    controller.destroy();
  }

  @Test
  public void receivedBackupProbeSurvivesActivityRecreation() {
    Uri uri = Uri.parse("content://media/external/downloads/42");
    var controller =
        Robolectric.buildActivity(
            NativeDataActivity.class,
            new Intent().putExtra("data_mode", "restore").putExtra("restore_uri", uri.toString()));
    controller.get().setTheme(com.deepseekharness.app.R.style.Theme_DeepseekHarness);
    controller.create(new android.os.Bundle()).start().resume().visible();
    var pending =
        new androidx.lifecycle.ViewModelProvider(controller.get())
            .get(NativeDataActivity.Pending.class);
    pending.protectionBusy = true;
    controller.recreate();
    var restored =
        new androidx.lifecycle.ViewModelProvider(controller.get())
            .get(NativeDataActivity.Pending.class);
    assertSame(pending, restored);
    assertEquals(uri.toString(), restored.incomingUri);
    restored.protectionBusy = false;
    restored.restoreProbe.setValue(new NativeDataActivity.RestoreProbe(uri, null, false, false));
    assertEquals(uri.toString(), restored.restoreUri);
    assertEquals(1, restored.restoreStep);
    assertNull(restored.incomingUri);
    controller.pause().stop().destroy();
  }

  @Test
  public void receivedArchiveOpensExistingPreflightInsteadOfCommittingOrPickingFile() {
    Uri uri = Uri.parse("content://media/external/downloads/42");
    var controller = Robolectric.buildActivity(VersionMigrationActivity.class, share(uri));
    var activity = controller.create().get();
    Intent launched = ((ShadowActivity) Shadow.extract(activity)).getNextStartedActivity();
    assertNotNull(launched);
    assertEquals(NativeDataActivity.class.getName(), launched.getComponent().getClassName());
    assertEquals(uri.toString(), launched.getStringExtra("restore_uri"));
    assertEquals("restore", launched.getStringExtra("data_mode"));
    assertTrue(activity.isFinishing());
    controller.destroy();
  }

  @Test
  public void malformedIncomingShareCannotOpenRestoreOrStartExport() {
    var controller =
        Robolectric.buildActivity(
            VersionMigrationActivity.class,
            new Intent(Intent.ACTION_SEND)
                .putExtra(Intent.EXTRA_STREAM, Uri.parse("file:///private/key")));
    var activity = controller.create().get();
    assertNull(((ShadowActivity) Shadow.extract(activity)).getNextStartedActivity());
    assertTrue(activity.isFinishing());
    controller.destroy();
  }

  private Intent share(Uri uri) {
    Intent intent =
        new Intent(Intent.ACTION_SEND)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    intent.setClipData(android.content.ClipData.newRawUri("backup", uri));
    org.robolectric.RuntimeEnvironment.getApplication()
        .grantUriPermission(
            org.robolectric.RuntimeEnvironment.getApplication().getPackageName(),
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION);
    return intent;
  }

  @Test
  public void changingKeyOrScopeInvalidatesThePreparedJobAndKeepsChoices() {
    var pending = new VersionMigrationActivity.Pending();
    pending.select(true, true);
    pending.job = "contains-key";
    assertTrue(pending.includeKey);
    assertTrue(pending.conversations);
    pending.select(true, true);
    assertEquals("contains-key", pending.job);
    pending.select(true, false);
    assertEquals("", pending.job);
    pending.job = "conversations";
    pending.select(false, false);
    assertEquals("", pending.job);
  }

  @Test
  public void exportRequestWaitsForUserAndActualCheckboxesKeepTheirStateOnRotation() {
    var app = org.robolectric.RuntimeEnvironment.getApplication();
    var jobs = com.deepseekharness.app.backup.NativeBackupJobs.get(app);
    String before = jobs.state().id;
    var controller =
        Robolectric.buildActivity(
            VersionMigrationActivity.class,
            new Intent(VersionMigrationIntents.REQUEST)
                .putExtra(VersionMigrationIntents.RECIPIENT, "io.github.sunsetrne.dsha"));
    controller.get().setTheme(com.deepseekharness.app.R.style.Theme_DeepseekHarness);
    controller.create().start().resume().visible();
    java.util.List<android.widget.CheckBox> options = new java.util.ArrayList<>();
    collectChecks(controller.get().findViewById(android.R.id.content), options);
    assertEquals(2, options.size());
    assertFalse(options.get(0).isChecked());
    assertFalse(options.get(1).isChecked());
    options.get(0).setChecked(true);
    options.get(1).setChecked(true);
    controller.recreate();
    options.clear();
    collectChecks(controller.get().findViewById(android.R.id.content), options);
    assertTrue(options.get(0).isChecked());
    assertTrue(options.get(1).isChecked());
    assertEquals(before, jobs.state().id);
    controller.pause().stop().destroy();
  }

  private void collectChecks(
      android.view.View view, java.util.List<android.widget.CheckBox> result) {
    if (view instanceof android.widget.CheckBox) result.add((android.widget.CheckBox) view);
    if (view instanceof android.view.ViewGroup) {
      var group = (android.view.ViewGroup) view;
      for (int i = 0; i < group.getChildCount(); i++) collectChecks(group.getChildAt(i), result);
    }
  }

  @Test
  public void migrationDetailsStayBehindShortHintsAndSelectionShowsCurrentStatus() {
    var controller = Robolectric.buildActivity(VersionMigrationActivity.class, new Intent());
    controller.get().setTheme(com.deepseekharness.app.R.style.Theme_DeepseekHarness);
    controller.create().start().resume().visible();
    java.util.List<android.widget.TextView> labels = new java.util.ArrayList<>();
    collectLabels(controller.get().findViewById(android.R.id.content), labels);
    assertFalse(labels.stream().anyMatch(v -> v.getText().toString().contains("Download/DSHA")));
    var hint =
        labels.stream().filter(v -> "迁移说明".contentEquals(v.getText())).findFirst().orElseThrow();
    assertTrue(hint.isClickable());
    hint.performClick();
    var dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog();
    labels.clear();
    collectLabels(dialog.findViewById(android.R.id.content), labels);
    assertTrue(labels.stream().anyMatch(v -> v.getText().toString().contains("未加密")));
    dialog.dismiss();
    java.util.List<android.widget.CheckBox> options = new java.util.ArrayList<>();
    collectChecks(controller.get().findViewById(android.R.id.content), options);
    options.get(0).setChecked(true);
    labels.clear();
    collectLabels(controller.get().findViewById(android.R.id.content), labels);
    var status =
        labels.stream().filter(v -> "选择已更新".contentEquals(v.getText())).findFirst().orElseThrow();
    assertTrue(status.isClickable());
    status.performClick();
    dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog();
    labels.clear();
    collectLabels(dialog.findViewById(android.R.id.content), labels);
    assertTrue(labels.stream().anyMatch(v -> v.getText().toString().contains("准备迁移")));
    dialog.dismiss();
    controller.pause().stop().destroy();
  }

  private void collectLabels(
      android.view.View view, java.util.List<android.widget.TextView> result) {
    if (view instanceof android.widget.TextView) result.add((android.widget.TextView) view);
    if (view instanceof android.view.ViewGroup) {
      var group = (android.view.ViewGroup) view;
      for (int i = 0; i < group.getChildCount(); i++) collectLabels(group.getChildAt(i), result);
    }
  }

  @Test
  public void migrationTitleUsesTheSelectedLanguageInsteadOfEnglishFallback() {
    assertEquals(
        "資料遷移", com.deepseekharness.app.util.UiText.choose("zh-Hant", "跨版本迁移", "Migrate data"));
    assertEquals(
        "データ移行", com.deepseekharness.app.util.UiText.choose("ja", "跨版本迁移", "Migrate data"));
  }

  @Test
  public void migrationWarningsAndRetryActionsAreLocalizedForEveryAdditionalLanguage() {
    String[][] messages = {
      {"跨版本迁移", "Migrate data"},
      {"迁移说明", "About migration"},
      {"包含原生 API Key", "Include native API key"},
      {"签名未核验，请选择可信版本", "Signature not verified; choose a trusted version"},
      {
        "将停止本版本的运行任务并导出所选数据。副本未加密，可能包含 API 凭据，仅交给你信任的版本。接收后仍需检查并确认恢复。",
        "This stops this app's running tasks and exports the selected data. The unencrypted copy may contain API credentials; choose a version you trust. The recipient still requires restore review and confirmation."
      },
      {"请等待当前作业结束，再点“继续接收”。", "Wait for the current work, then tap Continue import."}
    };
    for (String language : new String[] {"zh-Hant", "ja", "ko", "ru", "fr", "pt", "ar", "la"}) {
      for (String[] message : messages) {
        assertNotEquals(
            language + ": " + message[0],
            message[1],
            com.deepseekharness.app.util.UiText.choose(language, message[0], message[1]));
      }
    }
  }

  @Test
  public void ownedMigrationStatesShowShortConclusionsWithClickableDetails() throws Exception {
    var controller = Robolectric.buildActivity(VersionMigrationActivity.class, new Intent());
    controller.get().setTheme(com.deepseekharness.app.R.style.Theme_DeepseekHarness);
    controller.create().start().resume().visible();
    var pending =
        new androidx.lifecycle.ViewModelProvider(controller.get())
            .get(VersionMigrationActivity.Pending.class);
    pending.job = "owned";
    var constructor =
        com.deepseekharness.app.backup.NativeBackupJobs.State.class.getDeclaredConstructor(
            String.class,
            String.class,
            String.class,
            String.class,
            String.class,
            long.class,
            long.class,
            boolean.class);
    constructor.setAccessible(true);
    var changed =
        VersionMigrationActivity.class.getDeclaredMethod(
            "changed", com.deepseekharness.app.backup.NativeBackupJobs.State.class);
    changed.setAccessible(true);
    Object[][] states = {
      {true, "", "", "准备中"},
      {false, "", "EXPORT_FAILED", "未完成"},
      {false, "COMPLETE", "", "副本就绪"}
    };
    for (Object[] row : states) {
      changed.invoke(
          controller.get(),
          constructor.newInstance("owned", "EXPORTING", row[1], row[2], "", 0L, 0L, row[0]));
      java.util.List<android.widget.TextView> labels = new java.util.ArrayList<>();
      collectLabels(controller.get().findViewById(android.R.id.content), labels);
      var status =
          labels.stream()
              .filter(v -> row[3].equals(v.getText().toString()))
              .findFirst()
              .orElseThrow();
      assertTrue(status.isClickable());
      assertTrue(status.getText().length() <= 5);
    }
    controller.pause().stop().destroy();
  }
}
