package com.deepseekharness.app.backup;

import android.net.Uri;
import com.deepseekharness.app.util.VersionMigrationPolicy;

/** 发布器在完成目标读回后交出的不可变回执，不依赖随后归档移动的日志目录。 */
final class VerifiedExportHandoff {
  private final String operation;
  private final Uri uri;
  private final boolean readback;

  VerifiedExportHandoff(String operation, Uri uri, boolean readback) {
    this.operation = operation;
    this.uri = uri;
    this.readback = readback;
  }

  Uri forJob(String owned, NativeBackupJobs.State state) {
    return state != null
            && operation.equals(state.id)
            && VersionMigrationPolicy.ready(
                owned, state.id, state.busy, state.result, state.error, readback)
            && uri != null
            && "content".equals(uri.getScheme())
        ? uri
        : null;
  }
}
