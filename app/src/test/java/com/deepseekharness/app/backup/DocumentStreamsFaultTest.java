package com.deepseekharness.app.backup;

import static org.junit.Assert.*;

import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.pm.ProviderInfo;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.os.ParcelFileDescriptor;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowContentResolver;

/**
 * 备份文档流（{@link DocumentStreams#input} / {@link DocumentStreams#output}）的无手机故障回归。
 *
 * <p>主体用真实 Robolectric {@link ContentResolver} + 隔离 Provider + 临时文件，跑生产打开/读写/
 * 关闭/取消实现；Provider 只决定返回哪种描述符或抛哪种异常。所有临时文件都在测试私有目录，
 * 不接触共享存储、不联网、不改系统标准输入输出。
 *
 * <p>流级故障（阻塞读、普通读写 IOException、flush/close 抛错）单独用 {@link InjectedStreams}
 * 影子替换 {@link AssetFileDescriptor#createInputStream} / {@link AssetFileDescriptor#createOutputStream}
 * 的返回值。原因是真实 ContentResolver 会把 Provider 返回的描述符重建成只带 ParcelFileDescriptor
 * 的新描述符（读取还会走 openTypedAssetFileDescriptor），自定义描述符子类的流方法在这条真实路径上
 * 不会被执行；直接测子类会假覆盖。影子只替换流创建这一步，Provider 注册、ContentResolver 分发、
 * DocumentStreams 自身代码仍是生产实现。
 *
 * <p>有意不声称覆盖：真实远端 SAF Provider / 跨进程 binder、Provider 进程死亡、系统
 * DocumentsProvider 权限模型、真实磁盘 ENOSPC/EIO，以及打开阶段跨进程取消信号的真实 binder
 * 往返。打开取消用同进程 CancellationSignal 传输验证，阻塞 Provider 打开时由真实
 * control.cancel() 触发；跨进程行为未验证。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
public final class DocumentStreamsFaultTest {
  private static final String AUTH = "test.dsha.documentstreams";
  private static final Uri INPUT = Uri.parse("content://" + AUTH + "/input");
  private static final Uri OUTPUT = Uri.parse("content://" + AUTH + "/output");

  @Rule public TemporaryFolder temporary = new TemporaryFolder();

  private FaultProvider provider;
  private File tokenFile;

  /** Provider 返回描述符或抛异常；unchecked 异常会穿过真实 resolver 回到 DocumentStreams。 */
  public interface DescriptorFactory {
    AssetFileDescriptor create() throws FileNotFoundException;
  }

  /** 只实现打开路径的 Provider；其余方法保持不可用，避免测试误走别的数据面。 */
  public static final class FaultProvider extends ContentProvider {
    volatile DescriptorFactory input;
    volatile DescriptorFactory output;
    final AtomicInteger inputOpens = new AtomicInteger();
    final AtomicInteger outputOpens = new AtomicInteger();
    volatile String lastInputMode;
    volatile String lastOutputMode;

    volatile boolean blockOpen;
    volatile CountDownLatch openEntered;
    volatile CountDownLatch openRelease;
    final AtomicBoolean cancelObserved = new AtomicBoolean();

    @Override
    public boolean onCreate() {
      return true;
    }

    @Override
    public AssetFileDescriptor openAssetFile(Uri uri, String mode) throws FileNotFoundException {
      return open(mode, null);
    }

    @Override
    public AssetFileDescriptor openAssetFile(Uri uri, String mode, CancellationSignal signal)
        throws FileNotFoundException {
      return open(mode, signal);
    }

    @Override
    public AssetFileDescriptor openTypedAssetFile(Uri uri, String mimeType, Bundle opts)
        throws FileNotFoundException {
      return open("r", null);
    }

    @Override
    public AssetFileDescriptor openTypedAssetFile(
        Uri uri, String mimeType, Bundle opts, CancellationSignal signal)
        throws FileNotFoundException {
      return open("r", signal);
    }

    private AssetFileDescriptor open(String mode, CancellationSignal signal)
        throws FileNotFoundException {
      // DocumentStreams 的真实约定就是 "r"/"w"；按模式分流并记录，防止测试自说自话。
      boolean write = mode != null && mode.contains("w");
      DescriptorFactory factory = write ? output : input;
      if (write) {
        outputOpens.incrementAndGet();
        lastOutputMode = mode;
      } else {
        inputOpens.incrementAndGet();
        lastInputMode = mode;
      }
      if (blockOpen) {
        CountDownLatch entered = openEntered;
        if (entered != null) entered.countDown();
        CountDownLatch release = openRelease;
        if (signal != null) {
          signal.setOnCancelListener(
              () -> {
                cancelObserved.set(true);
                if (release != null) release.countDown();
              });
        }
        try {
          if (release == null || !release.await(5, TimeUnit.SECONDS))
            throw new OperationCanceledException("open-not-released");
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new OperationCanceledException("open-interrupted");
        }
        throw new OperationCanceledException("provider-cancelled");
      }
      return factory == null ? null : factory.create();
    }

    @Override
    public Cursor query(Uri uri, String[] columns, String selection, String[] args, String order) {
      return null;
    }

    @Override
    public String getType(Uri uri) {
      return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
      throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
      throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
      throw new UnsupportedOperationException();
    }
  }

  /**
   * 只替换描述符的流创建；关闭描述符仍走真实 AssetFileDescriptor.close，
   * 所以 Provider 的 ParcelFileDescriptor 生命周期仍被验证。
   */
  @Implements(AssetFileDescriptor.class)
  public static final class InjectedStreams {
    static volatile FileInputStream input;
    static volatile FileOutputStream output;

    @Implementation
    protected FileInputStream createInputStream() {
      return input;
    }

    @Implementation
    protected FileOutputStream createOutputStream() {
      return output;
    }
  }

  @Before
  public void setUp() throws Exception {
    InjectedStreams.input = null;
    InjectedStreams.output = null;
    provider = new FaultProvider();
    ProviderInfo info = new ProviderInfo();
    info.authority = AUTH;
    info.exported = true;
    info.grantUriPermissions = true;
    provider.attachInfo(RuntimeEnvironment.getApplication(), info);
    ShadowContentResolver.registerProviderInternal(AUTH, provider);
    tokenFile = temporary.newFile("descriptor-token.bin");
  }

  private ContentResolver resolver() {
    return RuntimeEnvironment.getApplication().getContentResolver();
  }

  private ParcelFileDescriptor token() throws FileNotFoundException {
    return ParcelFileDescriptor.open(tokenFile, ParcelFileDescriptor.MODE_READ_ONLY);
  }

  private static AssetFileDescriptor descriptor(ParcelFileDescriptor pfd) {
    return new AssetFileDescriptor(pfd, 0, AssetFileDescriptor.UNKNOWN_LENGTH);
  }

  private static void assertDescriptorClosed(ParcelFileDescriptor pfd) {
    assertThrows("AssetFileDescriptor 必须释放底层文件描述符", IllegalStateException.class, pfd::getFd);
  }

  @Test
  public void readsThroughIsolatedProviderAndReleasesDescriptor() throws Exception {
    byte[] expected = "real-saf-input".getBytes(StandardCharsets.UTF_8);
    File data = temporary.newFile("input.bin");
    Files.write(data.toPath(), expected);
    ParcelFileDescriptor pfd = ParcelFileDescriptor.open(data, ParcelFileDescriptor.MODE_READ_ONLY);
    provider.input = () -> descriptor(pfd);

    BackupControl control = new BackupControl(null);
    InputStream input = DocumentStreams.input(resolver(), INPUT, control);
    try {
      assertEquals("DocumentStreams 必须以只读模式打开", "r", provider.lastInputMode);
      assertEquals("Provider 只应打开一次", 1, provider.inputOpens.get());
      assertEquals(expected[0] & 0xff, input.read());
      byte[] rest = new byte[expected.length - 1];
      int total = 0;
      while (total < rest.length) {
        int count = input.read(rest, total, rest.length - total);
        if (count < 0) break;
        total += count;
      }
      assertEquals(expected.length - 1, total);
      assertArrayEquals(java.util.Arrays.copyOfRange(expected, 1, expected.length), rest);
      assertEquals("EOF 必须来自真实文件", -1, input.read());
      input.close();
      input.close();
    } finally {
      input.close();
    }
    assertDescriptorClosed(pfd);
  }

  @Test
  public void writesThroughIsolatedProviderAndReleasesDescriptor() throws Exception {
    byte[] expected = "real-saf-output".getBytes(StandardCharsets.UTF_8);
    File data = temporary.newFile("output.bin");
    ParcelFileDescriptor pfd =
        ParcelFileDescriptor.open(
            data,
            ParcelFileDescriptor.MODE_READ_WRITE
                | ParcelFileDescriptor.MODE_CREATE
                | ParcelFileDescriptor.MODE_TRUNCATE);
    provider.output = () -> descriptor(pfd);

    BackupControl control = new BackupControl(null);
    OutputStream output = DocumentStreams.output(resolver(), OUTPUT, control);
    try {
      assertEquals("DocumentStreams 必须以写模式打开", "w", provider.lastOutputMode);
      assertEquals("Provider 只应打开一次", 1, provider.outputOpens.get());
      output.write(expected[0]);
      output.write(expected, 1, expected.length - 1);
      output.flush();
      output.close();
      output.close();
    } finally {
      output.close();
    }
    assertArrayEquals(expected, Files.readAllBytes(data.toPath()));
    assertDescriptorClosed(pfd);
  }

  @Test
  public void nullDescriptorMapsToUnreadableOrWriteFailed() throws Exception {
    BackupControl control = new BackupControl(null);
    IOException readFailure =
        assertThrows(IOException.class, () -> DocumentStreams.input(resolver(), INPUT, control));
    assertEquals("SAF_UNREADABLE", readFailure.getMessage());
    assertEquals("r", provider.lastInputMode);

    IOException writeFailure =
        assertThrows(IOException.class, () -> DocumentStreams.output(resolver(), OUTPUT, control));
    assertEquals("SAF_WRITE_FAILED", writeFailure.getMessage());
    assertEquals("w", provider.lastOutputMode);
    assertTrue("Provider 必须被真实调用", provider.inputOpens.get() >= 1);
    assertTrue("Provider 必须被真实调用", provider.outputOpens.get() >= 1);
  }

  @Test
  public void securityExceptionAtOpenMapsToPermissionRevoked() {
    SecurityException denied = new SecurityException("revoked-by-provider");
    provider.input =
        () -> {
          throw denied;
        };
    provider.output =
        () -> {
          throw denied;
        };
    BackupControl control = new BackupControl(null);

    IOException readFailure =
        assertThrows(IOException.class, () -> DocumentStreams.input(resolver(), INPUT, control));
    assertEquals("SAF_PERMISSION_REVOKED", readFailure.getMessage());
    assertSame("原始 SecurityException 必须保留为 cause", denied, readFailure.getCause());

    IOException writeFailure =
        assertThrows(IOException.class, () -> DocumentStreams.output(resolver(), OUTPUT, control));
    assertEquals("SAF_PERMISSION_REVOKED", writeFailure.getMessage());
    assertSame("原始 SecurityException 必须保留为 cause", denied, writeFailure.getCause());
  }

  @Test
  public void cancelledBeforeOpenNeverTouchesProvider() {
    BackupControl control = new BackupControl(null);
    control.cancel();

    IOException readFailure =
        assertThrows(IOException.class, () -> DocumentStreams.input(resolver(), INPUT, control));
    assertTrue(readFailure instanceof InterruptedIOException);
    assertEquals("CANCELLED", readFailure.getMessage());

    IOException writeFailure =
        assertThrows(IOException.class, () -> DocumentStreams.output(resolver(), OUTPUT, control));
    assertTrue(writeFailure instanceof InterruptedIOException);
    assertEquals("CANCELLED", writeFailure.getMessage());

    assertEquals("取消后不得再打开 Provider 读取", 0, provider.inputOpens.get());
    assertEquals("取消后不得再打开 Provider 写入", 0, provider.outputOpens.get());
  }

  @Test
  public void cancelDuringBlockedProviderOpenBecomesInterruptedIo() throws Exception {
    provider.blockOpen = true;
    provider.openEntered = new CountDownLatch(1);
    provider.openRelease = new CountDownLatch(1);
    provider.input = () -> descriptor(token());

    BackupControl control = new BackupControl(null);
    ExecutorService worker = Executors.newSingleThreadExecutor();
    try {
      Future<IOException> opening =
          worker.submit(
              () -> {
                try {
                  DocumentStreams.input(resolver(), INPUT, control);
                  return null;
                } catch (IOException error) {
                  return error;
                }
              });
      assertTrue("Provider 打开必须已阻塞", provider.openEntered.await(2, TimeUnit.SECONDS));
      control.cancel();
      IOException failure = opening.get(2, TimeUnit.SECONDS);
      assertNotNull("取消后打开必须失败", failure);
      assertTrue("实际异常 " + failure, failure instanceof InterruptedIOException);
      assertEquals("CANCELLED", failure.getMessage());
      assertTrue("Provider 必须收到真实 CancellationSignal", provider.cancelObserved.get());
      assertEquals("取消后不得创建额外描述符", 1, provider.inputOpens.get());
    } finally {
      provider.openRelease.countDown();
      provider.blockOpen = false;
      worker.shutdownNow();
      assertTrue("打开线程必须在超时内退出", worker.awaitTermination(2, TimeUnit.SECONDS));
    }
  }

  @Test
  public void providerCancellationAtOpenMapsToInterruptedIo() {
    provider.input =
        () -> {
          throw new OperationCanceledException("provider-cancelled");
        };
    provider.output =
        () -> {
          throw new OperationCanceledException("provider-cancelled");
        };
    BackupControl control = new BackupControl(null);

    IOException readFailure =
        assertThrows(IOException.class, () -> DocumentStreams.input(resolver(), INPUT, control));
    assertTrue(
        "Provider 取消必须映射为 InterruptedIOException", readFailure instanceof InterruptedIOException);
    assertEquals("CANCELLED", readFailure.getMessage());
    assertTrue(readFailure.getCause() instanceof OperationCanceledException);
    assertFalse("control 本身没取消，不能把其他失败误报成取消", control.isCancelled());

    IOException writeFailure =
        assertThrows(IOException.class, () -> DocumentStreams.output(resolver(), OUTPUT, control));
    assertTrue(writeFailure instanceof InterruptedIOException);
    assertEquals("CANCELLED", writeFailure.getMessage());
    assertTrue(writeFailure.getCause() instanceof OperationCanceledException);
  }

  @Test
  @Config(shadows = InjectedStreams.class)
  public void blockedReadIsClosedByCancelAndBecomesInterruptedIo() throws Exception {
    ParcelFileDescriptor pfd = token();
    provider.input = () -> descriptor(pfd);
    BlockingInputStream stream = new BlockingInputStream(temporary.newFile("blocking.bin"));
    InjectedStreams.input = stream;

    BackupControl control = new BackupControl(null);
    ExecutorService worker = Executors.newSingleThreadExecutor();
    InputStream input = null;
    try {
      input = DocumentStreams.input(resolver(), INPUT, control);
      InputStream reader = input;
      Future<IOException> blocked =
          worker.submit(
              () -> {
                try {
                  reader.read(new byte[4]);
                  return null;
                } catch (IOException error) {
                  return error;
                }
              });
      assertTrue("读线程必须已进入底层阻塞读", stream.reading.await(2, TimeUnit.SECONDS));
      control.cancel();
      IOException failure = blocked.get(2, TimeUnit.SECONDS);
      assertNotNull("取消后阻塞读必须失败", failure);
      assertTrue("实际异常 " + failure, failure instanceof InterruptedIOException);
      assertEquals("CANCELLED", failure.getMessage());
      assertTrue("必须保留底层关闭异常作为 cause", failure.getCause() instanceof IOException);
      assertTrue("取消必须关闭底层流", stream.closeCalls.get() >= 1);
    } finally {
      stream.release.countDown();
      worker.shutdownNow();
      assertTrue("读线程必须在超时内退出", worker.awaitTermination(2, TimeUnit.SECONDS));
      InjectedStreams.input = null;
      if (input != null) input.close();
    }
    assertDescriptorClosed(pfd);
  }

  @Test
  @Config(shadows = InjectedStreams.class)
  public void readAndWriteIOExceptionPropagateUnchanged() throws Exception {
    IOException readBoom = new IOException("read-boom");
    IOException writeBoom = new IOException("write-boom");
    ParcelFileDescriptor inputPfd = token();
    ParcelFileDescriptor outputPfd = token();
    provider.input = () -> descriptor(inputPfd);
    provider.output = () -> descriptor(outputPfd);
    InjectedStreams.input = new ThrowingInputStream(temporary.newFile("read-fault.bin"), readBoom);
    InjectedStreams.output =
        new ThrowingOutputStream(temporary.newFile("write-fault.bin"), writeBoom);

    BackupControl control = new BackupControl(null);
    InputStream input = null;
    OutputStream output = null;
    try {
      input = DocumentStreams.input(resolver(), INPUT, control);
      InputStream reader = input;
      IOException readFailure = assertThrows(IOException.class, () -> reader.read(new byte[8]));
      assertSame("普通读 IOException 必须原样传播，不能改写", readBoom, readFailure);
      assertEquals("read-boom", readFailure.getMessage());
      assertFalse(control.isCancelled());

      output = DocumentStreams.output(resolver(), OUTPUT, control);
      OutputStream writer = output;
      IOException writeFailure =
          assertThrows(IOException.class, () -> writer.write(new byte[] {1, 2, 3}));
      assertSame("普通写 IOException 必须原样传播，不能改写", writeBoom, writeFailure);
      assertEquals("write-boom", writeFailure.getMessage());
      assertFalse(control.isCancelled());
    } finally {
      InjectedStreams.input = null;
      InjectedStreams.output = null;
      if (input != null) input.close();
      if (output != null) output.close();
    }
    assertDescriptorClosed(inputPfd);
    assertDescriptorClosed(outputPfd);
  }

  @Test
  @Config(shadows = InjectedStreams.class)
  public void flushFailurePropagatesAndCloseStillReleasesDescriptor() throws Exception {
    IOException boom = new IOException("flush-boom");
    File data = temporary.newFile("flush-fault.bin");
    FlushFailingOutputStream stream = new FlushFailingOutputStream(data, boom);
    ParcelFileDescriptor pfd = token();
    provider.output = () -> descriptor(pfd);
    InjectedStreams.output = stream;

    BackupControl control = new BackupControl(null);
    OutputStream output = DocumentStreams.output(resolver(), OUTPUT, control);
    try {
      output.write("before-flush".getBytes(StandardCharsets.UTF_8));
      IOException flushFailure = assertThrows(IOException.class, output::flush);
      assertSame(boom, flushFailure);

      // FilterOutputStream.close 会再次 flush，因此 close 也应传播同一异常；finally 仍需释放描述符。
      IOException closeFailure = assertThrows(IOException.class, output::close);
      assertSame(boom, closeFailure);
      output.close();
      assertEquals("底层流只应关闭一次", 1, stream.closeCalls.get());
      assertDescriptorClosed(pfd);
      assertEquals(
          "before-flush", new String(Files.readAllBytes(data.toPath()), StandardCharsets.UTF_8));
    } finally {
      InjectedStreams.output = null;
      output.close();
    }
  }

  @Test
  @Config(shadows = InjectedStreams.class)
  public void closeFailurePropagatesAndStillReleasesDescriptor() throws Exception {
    IOException boom = new IOException("close-boom");
    File data = temporary.newFile("close-fault.bin");
    CloseFailingOutputStream stream = new CloseFailingOutputStream(data, boom);
    ParcelFileDescriptor pfd = token();
    provider.output = () -> descriptor(pfd);
    InjectedStreams.output = stream;

    BackupControl control = new BackupControl(null);
    OutputStream output = DocumentStreams.output(resolver(), OUTPUT, control);
    try {
      output.write("before-close".getBytes(StandardCharsets.UTF_8));
      IOException closeFailure = assertThrows(IOException.class, output::close);
      assertSame(boom, closeFailure);
      assertEquals("底层流只应关闭一次", 1, stream.closeCalls.get());
      output.close();
      assertEquals("重复 close 不能再次触发底层 close", 1, stream.closeCalls.get());
      assertDescriptorClosed(pfd);
      assertEquals(
          "before-close", new String(Files.readAllBytes(data.toPath()), StandardCharsets.UTF_8));
    } finally {
      InjectedStreams.output = null;
      output.close();
    }
  }

  private static void assertNoCancellationCallbacks(BackupControl control) throws Exception {
    // 取消关闭在后台线程执行；同步检查注册表，避免立即读取计数产生假通过。
    java.lang.reflect.Field callbacks = BackupControl.class.getDeclaredField("cancellation");
    callbacks.setAccessible(true);
    assertTrue("关闭后不得遗留取消回调", ((java.util.Set<?>) callbacks.get(control)).isEmpty());
  }

  @Test
  @Config(shadows = InjectedStreams.class)
  public void doubleCloseIsIdempotentAndUnregistersCancellation() throws Exception {
    File inputData = temporary.newFile("tracked-input.bin");
    Files.write(inputData.toPath(), new byte[] {1, 2, 3});
    TrackingInputStream inputStream = new TrackingInputStream(inputData);
    ParcelFileDescriptor inputPfd = token();
    provider.input = () -> descriptor(inputPfd);
    InjectedStreams.input = inputStream;
    BackupControl inputControl = new BackupControl(null);

    InputStream input = DocumentStreams.input(resolver(), INPUT, inputControl);
    try {
      assertEquals(1, input.read());
      input.close();
      input.close();
      assertEquals("重复 close 只关闭底层流一次", 1, inputStream.closeCalls.get());
      assertDescriptorClosed(inputPfd);
      assertNoCancellationCallbacks(inputControl);
      inputControl.cancel();
      assertEquals("close 后必须移除读取取消回调", 1, inputStream.closeCalls.get());
    } finally {
      InjectedStreams.input = null;
      input.close();
    }

    File outputData = temporary.newFile("tracked-output.bin");
    TrackingOutputStream outputStream = new TrackingOutputStream(outputData);
    ParcelFileDescriptor outputPfd = token();
    provider.output = () -> descriptor(outputPfd);
    InjectedStreams.output = outputStream;
    BackupControl outputControl = new BackupControl(null);

    OutputStream output = DocumentStreams.output(resolver(), OUTPUT, outputControl);
    try {
      output.write(new byte[] {7});
      output.close();
      output.close();
      assertEquals("重复 close 只关闭底层流一次", 1, outputStream.closeCalls.get());
      assertDescriptorClosed(outputPfd);
      assertNoCancellationCallbacks(outputControl);
      outputControl.cancel();
      assertEquals("close 后必须移除写入取消回调", 1, outputStream.closeCalls.get());
    } finally {
      InjectedStreams.output = null;
      output.close();
    }
  }

  private static final class TrackingInputStream extends FileInputStream {
    final AtomicInteger closeCalls = new AtomicInteger();

    TrackingInputStream(File file) throws FileNotFoundException {
      super(file);
    }

    @Override
    public void close() throws IOException {
      closeCalls.incrementAndGet();
      super.close();
    }
  }

  private static class TrackingOutputStream extends FileOutputStream {
    final AtomicInteger closeCalls = new AtomicInteger();

    TrackingOutputStream(File file) throws FileNotFoundException {
      super(file);
    }

    @Override
    public void close() throws IOException {
      closeCalls.incrementAndGet();
      super.close();
    }
  }

  private static final class ThrowingInputStream extends FileInputStream {
    private final IOException failure;

    ThrowingInputStream(File file, IOException failure) throws FileNotFoundException {
      super(file);
      this.failure = failure;
    }

    @Override
    public int read(byte[] data, int offset, int count) throws IOException {
      throw failure;
    }
  }

  private static final class ThrowingOutputStream extends FileOutputStream {
    private final IOException failure;

    ThrowingOutputStream(File file, IOException failure) throws FileNotFoundException {
      super(file);
      this.failure = failure;
    }

    @Override
    public void write(byte[] data, int offset, int count) throws IOException {
      throw failure;
    }
  }

  private static final class FlushFailingOutputStream extends TrackingOutputStream {
    private final IOException failure;

    FlushFailingOutputStream(File file, IOException failure) throws FileNotFoundException {
      super(file);
      this.failure = failure;
    }

    @Override
    public void flush() throws IOException {
      throw failure;
    }
  }

  private static final class CloseFailingOutputStream extends FileOutputStream {
    final AtomicInteger closeCalls = new AtomicInteger();
    private final IOException failure;

    CloseFailingOutputStream(File file, IOException failure) throws FileNotFoundException {
      super(file);
      this.failure = failure;
    }

    @Override
    public void close() throws IOException {
      closeCalls.incrementAndGet();
      super.close();
      throw failure;
    }
  }

  /** 读阻塞在 latch 上；cancel 回调关闭底层流后 read 失败，模拟真实 SAF 流被关闭。 */
  private static final class BlockingInputStream extends FileInputStream {
    final CountDownLatch reading = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
    final AtomicInteger closeCalls = new AtomicInteger();
    volatile boolean closed;

    BlockingInputStream(File file) throws FileNotFoundException {
      super(file);
    }

    @Override
    public int read(byte[] data, int offset, int count) throws IOException {
      reading.countDown();
      try {
        if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("read-wait-timeout");
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new InterruptedIOException("read-interrupted");
      }
      if (closed) throw new IOException("closed-by-cancel");
      return -1;
    }

    @Override
    public void close() throws IOException {
      closed = true;
      closeCalls.incrementAndGet();
      try {
        super.close();
      } finally {
        release.countDown();
      }
    }
  }
}
