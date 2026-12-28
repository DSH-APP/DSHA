package com.deepseekharness.app.backup;

import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.Assert.*;

public class HostDataTransactionTest {
  @Rule public TemporaryFolder temporary = new TemporaryFolder();
  static final String ID = "11111111-2222-4333-8444-555555555555";

  static class DiskSettings implements HostDataTransaction.Settings {
    final File file;

    DiskSettings(File base) {
      file = new File(base, "settings.json");
    }

    public Map<String, Object> current() throws IOException {
      return BackupJson.read(Files.readAllBytes(file.toPath()), 1000);
    }

    public void apply(Map<String, Object> values) throws IOException {
      try (FileOutputStream out = new FileOutputStream(file)) {
        out.write(BackupJson.write(values, 1000));
        out.getFD().sync();
      }
    }
  }

  static HostDataTransaction open(File base, HostDataTransaction.Fault fault) throws IOException {
    return new HostDataTransaction(
        new JvmBackupFileSystem(),
        new File(base, ID),
        root -> {
          if (!Set.of("sessions", "settings").contains(root))
            throw new IOException("UNKNOWN_TARGET");
          return new File(base, "active/" + root);
        },
        new DiskSettings(base),
        fault);
  }

  static void fixture(File base) throws Exception {
    for (String dir :
        new String[] {
          ID,
          ID + "/candidate",
          ID + "/candidate/sessions",
          ID + "/candidate/settings",
          "active",
          "active/sessions",
          "active/settings"
        }) Files.createDirectories(new File(base, dir).toPath());
    for (String root : List.of("sessions", "settings")) {
      Files.writeString(new File(base, "active/" + root + "/data").toPath(), "old-" + root);
      Files.writeString(
          new File(base, ID + "/candidate/" + root + "/data").toPath(), "new-" + root);
    }
    new DiskSettings(base)
        .apply(new LinkedHashMap<>(Map.of("apiCipher", "old-cipher", "port", 3080)));
    var fs = new JvmBackupFileSystem();
    Map<String, String> before = new LinkedHashMap<>();
    for (String root : List.of("sessions", "settings"))
      before.put(
          root, BackupTree.digest(fs, new File(base, "active/" + root), new BackupControl(null)));
    open(base, null)
        .prepare(
            List.of("sessions", "settings"),
            before,
            new LinkedHashMap<>(Map.of("apiCipher", "new-cipher", "port", 3081)),
            new BackupControl(null));
  }

  static void old(File base) throws Exception {
    assertEquals("old-sessions", Files.readString(new File(base, "active/sessions/data").toPath()));
    assertEquals("old-settings", Files.readString(new File(base, "active/settings/data").toPath()));
    assertEquals("old-cipher", new DiskSettings(base).current().get("apiCipher"));
  }

  @Test
  public void commitAndLateRecoveryDoNotDiscardNewUserData() throws Exception {
    File base = temporary.newFolder();
    fixture(base);
    open(base, null).commit(new BackupControl(null));
    assertTrue(open(base, null).finalized());
    Files.writeString(
        new File(base, "active/sessions/data").toPath(), "new user message after restore");
    open(base, null).recover();
    assertEquals(
        "new user message after restore",
        Files.readString(new File(base, "active/sessions/data").toPath()));
    assertEquals(
        "old-sessions", Files.readString(new File(base, ID + "/previous/sessions/data").toPath()));
  }

  @Test
  public void changesSincePreviewRefuseCommit() throws Exception {
    File base = temporary.newFolder();
    fixture(base);
    Files.writeString(new File(base, "active/sessions/data").toPath(), "concurrent change");
    assertThrows(IOException.class, () -> open(base, null).commit(new BackupControl(null)));
    assertEquals(
        "concurrent change", Files.readString(new File(base, "active/sessions/data").toPath()));
  }

  @Test
  public void everyIoFailureRestoresFilesAndSettings() throws Exception {
    for (String phase :
        List.of(
            "old-sessions",
            "new-sessions",
            "old-settings",
            "new-settings",
            "files-committed",
            "settings-write",
            "settings-committed")) {
      File base = temporary.newFolder();
      fixture(base);
      assertThrows(
          IOException.class,
          () ->
              open(
                      base,
                      name -> {
                        if (name.equals(phase)) throw new IOException("INJECTED");
                      })
                  .commit(new BackupControl(null)));
      open(base, null).recover();
      old(base);
    }
  }

  @Test
  public void corruptPlanOrMarkerRetainsAllFiles() throws Exception {
    File base = temporary.newFolder();
    fixture(base);
    Files.writeString(new File(base, ID + "/finalized").toPath(), "corrupt");
    assertThrows(IOException.class, () -> open(base, null).recover());
    old(base);
    Files.delete(new File(base, ID + "/finalized").toPath());
    Files.writeString(new File(base, ID + "/plan.json").toPath(), "{bad");
    assertThrows(IOException.class, () -> open(base, null).recover());
    old(base);
  }

  @Test
  public void realProcessKillThenRecoveryAndKillDuringRollback() throws Exception {
    for (String phase :
        List.of("old-sessions", "new-settings", "settings-write", "settings-committed")) {
      File base = temporary.newFolder();
      fixture(base);
      killAt(base, phase, false);
      if (phase.equals("new-settings")) killAt(base, "rollback-new-settings", true);
      open(base, null).recover();
      open(base, null).recover();
      old(base);
    }
  }

  /** 构造已切换、未 finalized 的现场：previous 是旧树，目标是候选树，设置已切到新值。 */
  static void switched(File base) throws Exception {
    fixture(base);
    for (String root : List.of("sessions", "settings")) {
      Files.move(
          new File(base, "active/" + root).toPath(),
          new File(base, ID + "/previous/" + root).toPath());
      Files.move(
          new File(base, ID + "/candidate/" + root).toPath(),
          new File(base, "active/" + root).toPath());
    }
    new DiskSettings(base)
        .apply(new LinkedHashMap<>(Map.of("apiCipher", "new-cipher", "port", 3081)));
    TransactionMarkers.write(
        new JvmBackupFileSystem(), new File(base, ID), "switching", "TRANSACTION_MARKER");
  }

  static void retainedSentinel(File base, String slot, String content) throws Exception {
    Files.createDirectories(new File(base, ID + "/failed/" + slot).toPath());
    Files.writeString(new File(base, ID + "/failed/" + slot + "/data").toPath(), content);
  }

  @Test
  public void recoveryRetainsCandidateBesideExistingFailedTree() throws Exception {
    File base = temporary.newFolder();
    switched(base);
    retainedSentinel(base, "sessions", "retained-earlier");
    open(base, null).recover();
    old(base);
    assertEquals(
        "retained-earlier",
        Files.readString(new File(base, ID + "/failed/sessions/data").toPath()));
    assertEquals(
        "new-sessions",
        Files.readString(new File(base, ID + "/failed/sessions.1/data").toPath()));
    assertEquals(
        "new-settings", Files.readString(new File(base, ID + "/failed/settings/data").toPath()));
    assertFalse(new File(base, ID + "/previous/sessions").exists());
    open(base, null).recover();
    old(base);
    assertFalse(new File(base, ID + "/failed/sessions.2").exists());
  }

  @Test
  public void recoverySkipsOccupiedFailedSlots() throws Exception {
    File base = temporary.newFolder();
    switched(base);
    retainedSentinel(base, "sessions", "retained-earlier");
    retainedSentinel(base, "sessions.1", "retained-later");
    open(base, null).recover();
    old(base);
    assertEquals(
        "retained-earlier",
        Files.readString(new File(base, ID + "/failed/sessions/data").toPath()));
    assertEquals(
        "retained-later",
        Files.readString(new File(base, ID + "/failed/sessions.1/data").toPath()));
    assertEquals(
        "new-sessions",
        Files.readString(new File(base, ID + "/failed/sessions.2/data").toPath()));
  }

  @Test
  public void recoveryStillRefusesDivergedTarget() throws Exception {
    File base = temporary.newFolder();
    switched(base);
    retainedSentinel(base, "sessions", "retained-earlier");
    Files.writeString(new File(base, "active/sessions/data").toPath(), "diverged");
    IOException failure =
        assertThrows(IOException.class, () -> open(base, null).recover());
    assertEquals("FAILED_RETAINED_TARGET_CHANGED", failure.getMessage());
    assertEquals("diverged", Files.readString(new File(base, "active/sessions/data").toPath()));
    assertEquals(
        "old-sessions", Files.readString(new File(base, ID + "/previous/sessions/data").toPath()));
    assertEquals(
        "retained-earlier",
        Files.readString(new File(base, ID + "/failed/sessions/data").toPath()));
    assertFalse(new File(base, ID + "/failed/sessions.1").exists());
  }

  private void killAt(File base, String phase, boolean recover) throws Exception {
    File marker = new File(base, "reached-" + phase);
    String javaBinary =
        new File(
                System.getProperty("java.home"),
                "bin/"
                    + (System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java"))
            .getPath();
    Set<String> locations = new LinkedHashSet<>();
    for (Class<?> type :
        List.of(
            HostDataTransactionTest.class,
            HostDataTransaction.class,
            com.google.gson.stream.JsonReader.class,
            org.junit.Assert.class))
      locations.add(
          new File(type.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath());
    Process child =
        new ProcessBuilder(
                javaBinary,
                "-cp",
                String.join(File.pathSeparator, locations),
                HostTransactionCrashProcess.class.getName(),
                base.getPath(),
                phase,
                Boolean.toString(recover))
            .redirectErrorStream(true)
            .redirectOutput(new File(base, "child.log"))
            .start();
    long deadline = System.currentTimeMillis() + 15000;
    while (!marker.exists() && child.isAlive() && System.currentTimeMillis() < deadline)
      Thread.sleep(20);
    try {
      assertTrue("未到持久化边界：" + phase, marker.exists());
    } finally {
      child.destroyForcibly();
      assertTrue(child.waitFor(10, java.util.concurrent.TimeUnit.SECONDS));
    }
  }
}
