package com.deepseekharness.app.backup;

import static org.junit.Assert.*;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.ProviderInfo;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import com.deepseekharness.app.core.ConfigStore;
import java.io.*;
import java.lang.reflect.*;
import java.nio.file.Files;
import java.util.Arrays;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.Implementation;
import org.robolectric.shadows.ShadowContentResolver;

/** 真实复制/封装/摘要与ContentResolver；仅本机文件系统及隔离Provider的故障由夹具控制。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = android.app.Application.class)
public final class NativeBackupExportFaultTest {
  private static final String AUTH = "test.dsha.export.faults";
  private static final Uri TARGET = Uri.parse("content://" + AUTH + "/backup");
  private static final String NAME = "DSHA-data-v5-aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee.tar.gz";
  @Rule public TemporaryFolder temporary = new TemporaryFolder();

  enum Fault {
    NONE,
    EMPTY,
    TRUNCATED,
    CORRUPT,
    UNREADABLE,
    READ_DENIED,
    READ_CANCEL,
    WRITE_DENIED,
    FLUSH,
    CLOSE
  }

  public static final class Provider extends ContentProvider {
    File file;
    String name = NAME;
    BackupControl control;
    Fault fault = Fault.NONE;
    int queries, reads, writes, deletes;
    final java.util.List<ParcelFileDescriptor> descriptors = new java.util.ArrayList<>();

    @Override
    public boolean onCreate() {
      return true;
    }

    @Override
    public String getType(Uri uri) {
      return "application/gzip";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
      throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
      throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
      deletes++;
      throw new AssertionError("must not delete destination");
    }

    @Override
    public Cursor query(Uri uri, String[] columns, String selection, String[] args, String order) {
      queries++;
      MatrixCursor cursor = new MatrixCursor(columns);
      cursor.addRow(new Object[] {name, file.length()});
      return cursor;
    }

    @Override
    public AssetFileDescriptor openAssetFile(Uri uri, String mode) throws FileNotFoundException {
      return openAssetFile(uri, mode, null);
    }

    @Override
    public AssetFileDescriptor openTypedAssetFile(
        Uri uri, String type, android.os.Bundle opts, CancellationSignal signal)
        throws FileNotFoundException {
      return openAssetFile(uri, "r", signal);
    }

    @Override
    public AssetFileDescriptor openAssetFile(Uri uri, String mode, CancellationSignal signal)
        throws FileNotFoundException {
      boolean writing = mode.equals("w");
      if (writing) writes++;
      else reads++;
      if (writing && fault == Fault.WRITE_DENIED || !writing && fault == Fault.READ_DENIED)
        throw new SecurityException("test permission revoked");
      if (!writing && fault == Fault.UNREADABLE)
        throw new FileNotFoundException("test cannot read back");
      try {
        if (!writing) {
          byte[] content = Files.readAllBytes(file.toPath());
          if (fault == Fault.EMPTY) Files.write(file.toPath(), new byte[0]);
          if (fault == Fault.TRUNCATED)
            Files.write(file.toPath(), Arrays.copyOf(content, content.length / 2));
          if (fault == Fault.CORRUPT) {
            content[content.length / 2] ^= 1;
            Files.write(file.toPath(), content);
          }
        }
        ParcelFileDescriptor descriptor =
            ParcelFileDescriptor.open(
                file,
                writing
                    ? ParcelFileDescriptor.MODE_READ_WRITE | ParcelFileDescriptor.MODE_TRUNCATE
                    : ParcelFileDescriptor.MODE_READ_ONLY);
        descriptors.add(descriptor);
        if (!writing && fault == Fault.READ_CANCEL) control.cancel();
        return new AssetFileDescriptor(descriptor, 0, AssetFileDescriptor.UNKNOWN_LENGTH);
      } catch (IOException error) {
        throw new FileNotFoundException(error.toString());
      }
    }
  }

  /** Resolver 会重建描述符；仅流错误用影子注入，生产复制/摘要及描述符关闭照常执行。 */
  @Implements(AssetFileDescriptor.class)
  public static final class OutputFaultStreams {
    static Provider provider;

    @Implementation
    protected FileOutputStream createOutputStream() throws FileNotFoundException {
      return new FileOutputStream(provider.file) {
        @Override
        public void flush() throws IOException {
          if (provider.fault == Fault.FLUSH) throw new IOException("TEST_FLUSH_FAILED");
          super.flush();
        }

        @Override
        public void close() throws IOException {
          super.close();
          if (provider.fault == Fault.CLOSE) throw new IOException("TEST_CLOSE_FAILED");
        }
      };
    }
  }

  private final JvmBackupFileSystem fs = new JvmBackupFileSystem();
  private Context context;
  private NativeBackupJobs jobs;
  private File source, task;
  private byte[] original;
  private String expected;
  private Provider provider;
  private BackupControl control;

  @Before
  public void setup() throws Exception {
    context = RuntimeEnvironment.getApplication();
    original = BackupArchiveTest.archive();
    source = temporary.newFile("private-portable.dshbak");
    Files.write(source.toPath(), original);
    expected = BackupArchive.hex(BackupArchive.sha().digest(original));
    task = temporary.newFolder("operation");
    control = new BackupControl(null);
    provider = new Provider();
    provider.file = temporary.newFile("provider-target.tar.gz");
    provider.control = control;
    OutputFaultStreams.provider = provider;
    ProviderInfo info = new ProviderInfo();
    info.authority = AUTH;
    info.exported = true;
    provider.attachInfo(context, info);
    ShadowContentResolver.registerProviderInternal(AUTH, provider);
    Constructor<NativeBackupJobs> constructor =
        NativeBackupJobs.class.getDeclaredConstructor(Context.class);
    constructor.setAccessible(true);
    jobs = constructor.newInstance(context);
    field(jobs, "fs", fs);
    field(jobs, "task", task);
  }

  @After
  public void resetFaultStream() {
    OutputFaultStreams.provider = null;
  }

  private static void field(Object owner, String name, Object value) throws Exception {
    Field field = owner.getClass().getDeclaredField(name);
    field.setAccessible(true);
    field.set(owner, value);
  }

  private Object copy() throws Exception {
    Method method =
        NativeBackupJobs.class.getDeclaredMethod(
            "copyToDocument",
            File.class,
            String.class,
            Uri.class,
            String.class,
            BackupControl.class,
            byte[].class);
    method.setAccessible(true);
    try {
      return method.invoke(jobs, source, expected, TARGET, NAME, control, null);
    } catch (InvocationTargetException error) {
      if (error.getCause() instanceof Exception) throw (Exception) error.getCause();
      throw new AssertionError(error.getCause());
    }
  }

  private static Object result(Object copy, String name) throws Exception {
    Field field = copy.getClass().getDeclaredField(name);
    field.setAccessible(true);
    return field.get(copy);
  }

  private void privateSourcePreserved() throws Exception {
    assertArrayEquals(original, Files.readAllBytes(source.toPath()));
    assertFalse(new File(task, "export.tar.gz").exists());
    assertFalse(new File(task, "export-verified.dshbak").exists());
    assertEquals(0, provider.deletes);
    for (ParcelFileDescriptor descriptor : provider.descriptors)
      assertThrows("导出后必须释放目标描述符", IllegalStateException.class, descriptor::getFd);
  }

  @Test
  public void completeReadbackVerifiesActualEnvelopeAndPayload() throws Exception {
    Object copied = copy();
    assertEquals(true, result(copied, "readback"));
    assertEquals(
        BackupArchive.hex(BackupArchive.sha().digest(Files.readAllBytes(provider.file.toPath()))),
        result(copied, "sha256"));
    File restored = new File(temporary.newFolder(), "restored.dshbak");
    assertTrue(PortableBackupEnvelope.unwrapIfPresent(fs, provider.file, restored, control));
    assertArrayEquals(original, Files.readAllBytes(restored.toPath()));
    assertEquals(1, provider.writes);
    assertEquals(1, provider.reads);
    privateSourcePreserved();
  }

  private void badReadback(Fault fault) throws Exception {
    provider.fault = fault;
    IOException failure = assertThrows(IOException.class, this::copy);
    assertEquals("DESTINATION_CHECKSUM", failure.getMessage());
    assertEquals(1, provider.reads);
    privateSourcePreserved();
  }

  @Test
  public void emptyReadbackIsNotVerifiedOrDowngradedToUnreadable() throws Exception {
    badReadback(Fault.EMPTY);
  }

  @Test
  public void truncatedReadbackIsHardFailure() throws Exception {
    badReadback(Fault.TRUNCATED);
  }

  @Test
  public void corruptReadbackIsHardFailure() throws Exception {
    badReadback(Fault.CORRUPT);
  }

  private void unreadable(Fault fault) throws Exception {
    provider.fault = fault;
    assertEquals(false, result(copy(), "readback"));
    assertTrue(provider.file.length() > 0);
    privateSourcePreserved();
  }

  @Test
  public void unsupportedReadbackRemainsExplicitlyUnverified() throws Exception {
    unreadable(Fault.UNREADABLE);
  }

  @Test
  public void revokedReadPermissionRemainsUnverified() throws Exception {
    unreadable(Fault.READ_DENIED);
  }

  @Test
  public void cancellationDuringReadbackIsNotDowngradedToUnverified() throws Exception {
    provider.fault = Fault.READ_CANCEL;
    assertEquals("CANCELLED", assertThrows(InterruptedIOException.class, this::copy).getMessage());
    privateSourcePreserved();
  }

  private void outputFailure(Fault fault, String code) throws Exception {
    provider.fault = fault;
    assertEquals(code, assertThrows(IOException.class, this::copy).getMessage());
    assertEquals(0, provider.reads);
    privateSourcePreserved();
  }

  @Test
  @Config(shadows = OutputFaultStreams.class)
  public void flushFailureCannotReturnVerifiedCopy() throws Exception {
    outputFailure(Fault.FLUSH, "TEST_FLUSH_FAILED");
  }

  @Test
  @Config(shadows = OutputFaultStreams.class)
  public void closeFailureCannotReturnVerifiedCopy() throws Exception {
    outputFailure(Fault.CLOSE, "TEST_CLOSE_FAILED");
  }

  @Test
  public void revokedWritePermissionFailsBeforeReadback() throws Exception {
    outputFailure(Fault.WRITE_DENIED, "SAF_PERMISSION_REVOKED");
  }

  @Test
  public void changedDisplayNameIsRejectedBeforeOpeningTarget() throws Exception {
    provider.name = "existing-user-backup.tar.gz";
    assertEquals("DESTINATION_NOT_NEW", assertThrows(IOException.class, this::copy).getMessage());
    assertEquals(0, provider.writes);
    privateSourcePreserved();
  }

  @Test
  public void nonemptyTargetIsRejectedAndItsBytesKept() throws Exception {
    byte[] previous = {7, 8, 9};
    Files.write(provider.file.toPath(), previous);
    assertEquals("DESTINATION_NOT_NEW", assertThrows(IOException.class, this::copy).getMessage());
    assertArrayEquals(previous, Files.readAllBytes(provider.file.toPath()));
    assertEquals(0, provider.writes);
    privateSourcePreserved();
  }

  @Test
  public void lastRegisteredBackupCannotBecomeDestination() throws Exception {
    new ConfigStore(context).recordVerifiedNativeBackup(TARGET.toString(), NAME, "application");
    assertEquals(
        "EXISTING_BACKUP_DESTINATION", assertThrows(IOException.class, this::copy).getMessage());
    assertEquals(0, provider.queries);
    assertEquals(0, provider.writes);
    privateSourcePreserved();
  }
}
