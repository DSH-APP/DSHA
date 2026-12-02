package com.deepseekharness.app.runtime;

import static org.junit.Assert.*;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.system.StructTimespec;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.rules.TemporaryFolder;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

/** 真实临时证据文件；只替代内核与Android元数据，不替代生产确认和退休代码。 */
@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = 34,
    manifest = Config.NONE,
    application = android.app.Application.class,
    shadows = WebStoppedIdentityRecoveryTest.Metadata.class)
public final class WebStoppedIdentityRecoveryTest {
  @Implements(Os.class)
  public static class Metadata {
    static String unsafePath;
    static boolean link;
    static boolean unreadable;
    static int signals;

    @Implementation
    protected static StructStat lstat(String path) throws ErrnoException {
      File file = new File(path);
      boolean unsafe = path.equals(unsafePath);
      if (unsafe && unreadable) throw new ErrnoException("lstat", OsConstants.EACCES);
      if (!file.exists() && !(unsafe && link))
        throw new ErrnoException("lstat", OsConstants.ENOENT);
      int type =
          unsafe && link
              ? OsConstants.S_IFLNK
              : file.isDirectory() ? OsConstants.S_IFDIR : OsConstants.S_IFREG;
      int uid = android.os.Process.myUid() + (unsafe && !link ? 1 : 0);
      return new StructStat(
          1,
          2,
          type | 0700,
          1,
          uid,
          uid,
          0,
          file.length(),
          new StructTimespec(1, 0),
          new StructTimespec(1, 0),
          new StructTimespec(1, 0),
          4096,
          1);
    }

    @Implementation
    protected static StructStat stat(String path) throws ErrnoException {
      return lstat(path);
    }

    @Implementation
    protected static void chmod(String path, int mode) {}

    @Implementation
    protected static void kill(int pid, int signal) {
      signals++;
    }

    @Implementation
    protected static void rename(String source, String destination) throws ErrnoException {
      try {
        Files.move(
            new File(source).toPath(),
            new File(destination).toPath(),
            StandardCopyOption.REPLACE_EXISTING);
      } catch (IOException failure) {
        throw new ErrnoException("rename", OsConstants.EIO);
      }
    }
  }

  private static final class Kernel extends WebProcessManager {
    final File home;
    ProcessState observed = new ProcessState(Kind.GONE, null, "");
    boolean owned;
    boolean scanUnavailable;
    ScanAction duringScan;

    Kernel(File home) {
      super(null);
      this.home = home;
    }

    @Override
    File root() {
      return home;
    }

    @Override
    ProcessState inspect(int pid) {
      assertEquals(42, pid);
      return observed;
    }

    @Override
    boolean hasOwnedWeb() throws IOException {
      if (scanUnavailable) throw new IOException("PROC_SCAN_UNKNOWN");
      if (duringScan != null) duringScan.run();
      return owned;
    }
  }

  private interface ScanAction {
    void run() throws IOException;
  }

  @Rule public TemporaryFolder temporary = new TemporaryFolder();
  private File home, pid, identity;
  private Kernel kernel;

  @Before
  public void setUp() throws Exception {
    Metadata.unsafePath = null;
    Metadata.link = false;
    Metadata.unreadable = false;
    Metadata.signals = 0;
    home = temporary.newFolder("root");
    pid = new File(home, ".dsha-web.pid");
    identity = new File(home, ".dsha-web.identity");
    Files.writeString(pid.toPath(), "42\n");
    Files.writeString(identity.toPath(), "damaged ".repeat(32));
    kernel = new Kernel(home);
  }

  @org.junit.After
  public void noSignalsWereSent() {
    assertEquals(0, Metadata.signals);
  }

  @Test
  public void goneWithOversizedIdentityCanConfirmAndRetireOnlyOldMetadata() throws Exception {
    File userData = new File(home, "user-data.txt");
    Files.writeString(userData.toPath(), "keep");
    assertTrue(kernel.confirmStopped(false));
    assertFalse(pid.exists());
    assertEquals("42\n", Files.readString(new File(home, ".dsha-web.pid.stale").toPath()));
    assertFalse(identity.exists());
    assertEquals("keep", Files.readString(userData.toPath()));
  }

  @Test
  public void foreignProcessWithOversizedIdentityCanConfirmExitOfOldInstance() throws Exception {
    kernel.observed =
        new WebProcessManager.ProcessState(WebProcessManager.Kind.OTHER, null, "other", true);
    assertTrue(kernel.confirmStopped(false));
    assertFalse(pid.exists());
  }

  @Test
  public void liveOrDeniedWithCorruptIdentityRemainBlocked() throws Exception {
    for (var kind :
        new WebProcessManager.Kind[] {
          WebProcessManager.Kind.WEB, WebProcessManager.Kind.OTHER, WebProcessManager.Kind.DENIED
        }) {
      kernel.observed = new WebProcessManager.ProcessState(kind, null, "unknown");
      try {
        kernel.confirmStopped(false);
        fail("must retain unconfirmed identity");
      } catch (IOException expected) {
        assertTrue(pid.exists());
        assertTrue(identity.exists());
      }
    }
  }

  @Test
  public void trackedLauncherOrOwnedWebPreventsRetirement() throws Exception {
    assertFalse(kernel.confirmStopped(true));
    kernel.owned = true;
    assertFalse(kernel.confirmStopped(false));
    assertTrue(pid.exists());
    assertTrue(identity.exists());
  }

  @Test
  public void unsafeIdentityPathOrOwnerIsRejectedBeforeRetirement() throws Exception {
    Metadata.unsafePath = identity.getAbsolutePath();
    for (boolean link : new boolean[] {true, false}) {
      Metadata.link = link;
      try {
        kernel.confirmStopped(false);
        fail("unsafe identity must remain");
      } catch (IOException expected) {
        assertTrue(pid.exists());
        assertTrue(identity.exists());
      }
    }
  }

  @Test
  public void malformedShortIdentityAlsoDoesNotBlockProvenExit() throws Exception {
    Files.writeString(identity.toPath(), "not-a-birth");
    assertTrue(kernel.confirmStopped(false));
    assertFalse(pid.exists());
  }

  @Test
  public void missingIdentityDoesNotBlockProvenExit() throws Exception {
    Files.delete(identity.toPath());
    assertTrue(kernel.confirmStopped(false));
  }

  @Test
  public void danglingLinkAndDirectoryAreNeverRemoved() throws Exception {
    Files.delete(identity.toPath());
    Metadata.unsafePath = identity.getAbsolutePath();
    Metadata.link = true;
    try {
      kernel.confirmStopped(false);
      fail();
    } catch (IOException expected) {
      assertTrue(pid.exists());
    }
    Metadata.unsafePath = null;
    Metadata.link = false;
    assertTrue(identity.mkdir());
    try {
      kernel.confirmStopped(false);
      fail();
    } catch (IOException expected) {
      assertTrue(identity.isDirectory());
      assertTrue(pid.exists());
    }
  }

  @Test
  public void unknownMetadataOrScanCannotConfirmExit() throws Exception {
    Metadata.unsafePath = identity.getAbsolutePath();
    Metadata.unreadable = true;
    try {
      kernel.confirmStopped(false);
      fail();
    } catch (IOException expected) {
      assertTrue(identity.exists());
    }
    Metadata.unsafePath = null;
    kernel.scanUnavailable = true;
    try {
      kernel.confirmStopped(false);
      fail();
    } catch (IOException expected) {
      assertTrue(identity.exists());
      assertTrue(pid.exists());
    }
  }

  @Test
  public void pidReplacedDuringFinalScanIsNotRetiredOrReportedStopped() throws Exception {
    kernel.duringScan =
        () -> {
          Files.writeString(pid.toPath(), "43\n");
          Files.writeString(identity.toPath(), "43 999\n");
        };
    assertFalse(kernel.confirmStopped(false));
    assertEquals("43\n", Files.readString(pid.toPath()));
    assertEquals("43 999\n", Files.readString(identity.toPath()));
  }

  @Test
  public void identityReplacedWithLinkDuringScanKeepsReplacement() throws Exception {
    kernel.duringScan =
        () -> {
          Metadata.unsafePath = identity.getAbsolutePath();
          Metadata.link = true;
        };
    try {
      kernel.confirmStopped(false);
      fail();
    } catch (IOException expected) {
      assertTrue(identity.exists());
    }
  }
}
