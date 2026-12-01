package com.deepseekharness.app.ui;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;
import com.deepseekharness.app.R;
import com.deepseekharness.app.backup.*;
import com.deepseekharness.app.util.UiText;
import com.deepseekharness.app.util.VersionMigrationPolicy;

/** 用户发起的跨包交接；既有作业持有数据锁，接收端继续走预检与原生确认。 */
public final class VersionMigrationActivity extends AppCompatActivity {
  public static final class Pending extends ViewModel {
    String job = "";
    boolean conversations, includeKey;

    void select(boolean conversations, boolean includeKey) {
      if (this.conversations != conversations || this.includeKey != includeKey) job = "";
      this.conversations = conversations;
      this.includeKey = includeKey;
    }
  }

  private Pending pending;
  private NativeBackupJobs jobs;
  private TextView status;
  private Button export, send;
  private CheckBox conversations, key;
  private String recipient;

  private static String t(String zh, String en) {
    return UiText.choose(zh, en);
  }

  @Override
  protected void onCreate(Bundle saved) {
    super.onCreate(saved);
    Intent input = getIntent();
    String action = input.getAction();
    if (Intent.ACTION_SEND.equals(action)
        || Intent.ACTION_VIEW.equals(action)
        || Intent.ACTION_SEND_MULTIPLE.equals(action)) {
      Uri archive = VersionMigrationIntents.input(input);
      if (archive != null
          && checkUriPermission(
                  archive,
                  android.os.Process.myPid(),
                  android.os.Process.myUid(),
                  Intent.FLAG_GRANT_READ_URI_PERMISSION)
              == android.content.pm.PackageManager.PERMISSION_GRANTED) {
        try {
          startActivity(VersionMigrationIntents.restore(this, archive));
        } catch (RuntimeException unavailable) {
          Toast.makeText(
                  this,
                  t("无法打开恢复入口，请在数据与备份中重试。", "Could not open restore. Try Backup and restore."),
                  Toast.LENGTH_LONG)
              .show();
        }
      } else
        Toast.makeText(
                this, t("请选择单个可读取的备份文件。", "Choose one readable backup file."), Toast.LENGTH_LONG)
            .show();
      finish();
      return;
    }
    if (VersionMigrationIntents.REQUEST.equals(action)) {
      String requested = input.getStringExtra(VersionMigrationIntents.RECIPIENT);
      if (VersionMigrationPolicy.allowedPackage(requested, getPackageName())) recipient = requested;
    }
    pending = new ViewModelProvider(this).get(Pending.class);
    jobs = NativeBackupJobs.get(this);
    CardPage page = new CardPage(this, t("跨版本迁移", "Migrate data"), null);
    UiNavigation.addHeader(this, page.root, t("跨版本迁移", "Migrate data"), this::finish);
    var card = page.card();
    page.button(card, t("迁入数据", "Import data"), false, () -> openChooser(null));
    page.button(
        card,
        t("选择备份", "Choose backup"),
        false,
        () ->
            startActivity(
                new Intent(this, NativeDataActivity.class).putExtra("data_mode", "restore")));
    var options = page.card();
    conversations = new CheckBox(this);
    conversations.setText(
        t("同时迁移对话、附件和用户插件", "Also include conversations, attachments and user plugins"));
    conversations.setTextColor(getColor(R.color.shell_text));
    conversations.setChecked(pending.conversations);
    options.addView(conversations);
    key = new CheckBox(this);
    key.setText(t("包含原生 API Key", "Include native API key"));
    key.setTextColor(getColor(R.color.shell_text));
    key.setChecked(pending.includeKey);
    options.addView(key);
    TextView explanation = page.text("", 13, R.color.shell_text_secondary);
    options.addView(explanation);
    InfoHint.bind(
        explanation,
        t("跨版本迁移", "Migrate data"),
        t("迁移说明", "About migration"),
        t(
                "默认迁移设置。备份可能含有 Web 或插件凭据；系统权限不随数据迁移。",
                "Settings are included by default. Web or plugin credentials may be present. System permissions are not transferred.")
            + "\n\n"
            + t(
                "迁移副本会保留在 Download/DSHA，未加密。完成后可自行删除；旧版原数据保留。两边需安装支持迁移的版本，历史版本可用普通备份恢复。",
                "An unencrypted migration copy remains in Download/DSHA; you may delete it afterwards. Original data is retained. Both apps need migration support; older versions can use normal backup and restore."));
    if (recipient != null)
      options.addView(
          page.text(t("接收版本：", "Recipient: ") + recipient, 13, R.color.shell_text_secondary));
    status = page.text("", 13, R.color.shell_text_secondary);
    page.card().addView(status);
    showStatus(
        t("待准备", "Not prepared"),
        t("请选择迁移范围，再准备副本。", "Choose the data to migrate, then prepare a copy."));
    export =
        page.button(
            page.footer,
            t("准备迁移", "Prepare migration"),
            true,
            () -> {
              if (jobs.state().busy) return;
              NativeDataLocations.Selection selected = new NativeDataLocations.Selection();
              selected.scope = conversations.isChecked() ? "application" : "settings";
              selected.includeApiKey = key.isChecked();
              new DshaDialogBuilder(this, true)
                  .setTitle(t("准备迁移", "Prepare migration"))
                  .setMessage(
                      t(
                          "将停止本版本的运行任务并导出所选数据。副本未加密，可能包含 API 凭据，仅交给你信任的版本。接收后仍需检查并确认恢复。",
                          "This stops this app's running tasks and exports the selected data. The unencrypted copy may contain API credentials; choose a version you trust. The recipient still requires restore review and confirmation."))
                  .setPositiveButton(t("继续", "Continue"), (d, w) -> startExport(selected))
                  .setNegativeButton(t("取消", "Cancel"), null)
                  .show();
            });
    send =
        page.button(
            page.footer,
            t("选择版本", "Choose app"),
            false,
            () -> {
              Uri archive = jobs.verifiedExportUri(pending.job);
              if (archive != null) openChooser(archive);
              else
                showStatus(
                    t("副本失效", "Copy expired"),
                    t(
                        "所选副本已失效，请重新准备迁移。",
                        "The selected copy is no longer current. Prepare migration again."));
            });
    send.setEnabled(false);
    page.button(
        page.footer,
        t("取消迁移", "Cancel migration"),
        false,
        () -> {
          synchronized (jobs) {
            if (!pending.job.isEmpty() && pending.job.equals(jobs.state().id)) jobs.cancel();
          }
        });
    setContentView(page.root);
    PressFeedback.attachButtons(findViewById(android.R.id.content));
    android.widget.CompoundButton.OnCheckedChangeListener selectionChanged =
        (button, checked) -> {
          pending.select(conversations.isChecked(), key.isChecked());
          send.setEnabled(jobs.verifiedExportUri(pending.job) != null);
          showStatus(
              t("选择已更新", "Selection updated"),
              t(
                  "选择已更新，请按所选范围准备迁移。",
                  "Selection updated. Prepare migration for the selected data."));
        };
    conversations.setOnCheckedChangeListener(selectionChanged);
    key.setOnCheckedChangeListener(selectionChanged);
    jobs.changes().observe(this, this::changed);
  }

  private void startExport(NativeDataLocations.Selection selected) {
    synchronized (jobs) {
      if (!jobs.exportToDownloads(selected, false)) {
        showStatus(
            t("暂不可用", "Unavailable"),
            t(
                "当前无法开始迁移，请先完成其他作业或处理维护提示。",
                "Cannot start migration. Finish other work or resolve maintenance first."));
        return;
      }
      pending.job = jobs.state().id;
      pending.conversations = "application".equals(selected.scope);
      pending.includeKey = selected.includeApiKey;
      conversations.setChecked(pending.conversations);
      key.setChecked(pending.includeKey);
    }
    changed(jobs.state());
  }

  private void changed(NativeBackupJobs.State state) {
    export.setEnabled(!state.busy);
    conversations.setEnabled(!state.busy);
    key.setEnabled(!state.busy);
    send.setEnabled(jobs.verifiedExportUri(pending.job) != null);
    if (!state.id.equals(pending.job) || pending.job.isEmpty()) return;
    if (state.busy) {
      showStatus(
          t("准备中", "Preparing"),
          t("正在安全停止任务并准备迁移副本…", "Safely stopping tasks and preparing a migration copy…"));
      return;
    }
    if (!VersionMigrationPolicy.ready(
        pending.job, state.id, false, state.result, state.error, true)) {
      showStatus(
          t("未完成", "Incomplete"),
          t(
              "迁移副本未完成，原数据保留。可重试或使用普通备份。",
              "Migration copy incomplete; original data retained. Retry or use normal backup."));
      return;
    }
    showStatus(
        t("副本就绪", "Copy ready"),
        t(
            "副本已就绪，请选择接收版本；尚未恢复到对方。",
            "Copy ready. Choose the recipient; its data has not been restored yet."));
  }

  private void openChooser(Uri archive) {
    try {
      var targets =
          VersionMigrationIntents.targets(this, archive, archive == null ? null : recipient);
      if (!targets.isEmpty()) {
        String[] labels = new String[targets.size()];
        for (int i = 0; i < targets.size(); i++) {
          var component = targets.get(i).getComponent();
          labels[i] =
              getPackageManager().getActivityInfo(component, 0).loadLabel(getPackageManager())
                  + "\n"
                  + component.getPackageName()
                  + "\n"
                  + t("签名未核验，请选择可信版本", "Signature not verified; choose a trusted version");
        }
        new DshaDialogBuilder(this, true)
            .setTitle(
                archive == null
                    ? t("选择旧版本", "Choose previous version")
                    : t("选择接收版本", "Choose receiving version"))
            .setItems(
                labels,
                (dialog, which) -> {
                  if (archive != null && !archive.equals(jobs.verifiedExportUri(pending.job))) {
                    showStatus(
                        t("副本失效", "Copy expired"),
                        t(
                            "副本已失效，请重新准备迁移。",
                            "The copy is no longer current. Prepare migration again."));
                    return;
                  }
                  try {
                    startActivity(targets.get(which));
                  } catch (RuntimeException unavailable) {
                    showStatus(
                        t("打开失败", "Could not open"),
                        t("无法打开所选版本，请重试。", "Could not open the selected version. Retry."));
                  }
                })
            .setNegativeButton(t("取消", "Cancel"), null)
            .show();
      } else
        showStatus(
            t("未找到版本", "No app found"),
            t(
                "没有找到支持迁移的其他版本。请安装支持此功能的版本，或使用已有备份恢复。",
                "No other migration-capable version found. Install one or restore an existing backup."));
    } catch (Exception unavailable) {
      showStatus(
          t("打开失败", "Could not open"),
          t(
              "无法打开迁移目标，请重试或使用已有备份。",
              "Could not open migration target. Retry or use an existing backup."));
    }
  }

  private void showStatus(String summary, String details) {
    UiMotion.crossFadeText(status, summary);
    InfoHint.bindOnSurface(status, t("跨版本迁移", "Migrate data"), summary, details);
  }
}
