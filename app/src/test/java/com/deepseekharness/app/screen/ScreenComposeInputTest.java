package com.deepseekharness.app.screen;

import static org.junit.Assert.*;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Rect;
import android.util.SparseArray;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import com.deepseekharness.app.DshaAccessibilityService;
import com.deepseekharness.app.capabilities.CapabilityBroker;
import com.deepseekharness.app.capabilities.CapabilityRequest;
import com.deepseekharness.app.capabilities.ScreenTargetEvidence;
import com.deepseekharness.app.core.RuntimeSnapshot;
import com.deepseekharness.app.util.ScreenConnectionEpoch;
import com.deepseekharness.app.util.ScreenNodeLeaseStore;
import com.deepseekharness.app.util.ScreenObservationLedger;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowAccessibilityNodeInfo;
import org.robolectric.shadows.ShadowAccessibilityService;
import org.robolectric.shadows.ShadowAccessibilityWindowInfo;

/** 无焦点标记的节点夹具；运行真实执行器/租约/broker，不模拟真实 Compose 或 IME。 */
@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = 34,
    manifest = Config.NONE,
    application = android.app.Application.class,
    shadows = {ScreenComposeInputTest.Windows.class, ScreenComposeInputTest.Focus.class})
public final class ScreenComposeInputTest {
  private static final String PACKAGE = "org.example.compose";
  private static final int WINDOW = 41;

  @Implements(AccessibilityService.class)
  public static class Windows extends ShadowAccessibilityService {
    static AccessibilityWindowInfo source;

    @Implementation
    protected SparseArray<List<AccessibilityWindowInfo>> getWindowsOnAllDisplays() {
      var windows = new SparseArray<List<AccessibilityWindowInfo>>();
      windows.put(0, List.of(AccessibilityWindowInfo.obtain(source)));
      return windows;
    }
  }

  @Implements(AccessibilityNodeInfo.class)
  public static class Focus extends ShadowAccessibilityNodeInfo {
    static AccessibilityNodeInfo input;

    @Implementation
    protected AccessibilityNodeInfo findFocus(int kind) {
      return kind == AccessibilityNodeInfo.FOCUS_INPUT && input != null
          ? AccessibilityNodeInfo.obtain(input)
          : null;
    }
  }

  private DshaAccessibilityService service;
  private AccessibilityNodeInfo root, editor;
  private ScreenRequestContext context;
  private CapabilityRequest request;
  private CapabilityBroker broker;
  private ScreenConnectionEpoch<DshaAccessibilityService> connection;
  private ScreenNodeLeaseStore<ScreenSemanticNode> nodes;
  private ScreenActionExecutor executor;
  private final AtomicInteger writes = new AtomicInteger();
  private String received;
  private String tree, node;
  private ScreenSemanticNode observed;

  @Before
  public void prepare() {
    Focus.input = null;
    service = Robolectric.buildService(DshaAccessibilityService.class).get();
    var window = AccessibilityWindowInfo.obtain();
    ShadowAccessibilityWindowInfo w = Shadow.extract(window);
    w.setDisplayId(0);
    w.setId(WINDOW);
    w.setType(AccessibilityWindowInfo.TYPE_APPLICATION);
    w.setFocused(true);
    w.setActive(true);
    w.setBoundsInScreen(new Rect(0, 0, 1000, 1800));
    root = AccessibilityNodeInfo.obtain(new View(RuntimeEnvironment.getApplication()));
    root.setPackageName(PACKAGE);
    root.setBoundsInScreen(new Rect(0, 0, 1000, 1800));
    root.setVisibleToUser(true);
    Shadow.<ShadowAccessibilityNodeInfo>extract(root).setAccessibilityWindowInfo(window);
    editor = AccessibilityNodeInfo.obtain(new View(RuntimeEnvironment.getApplication()));
    editor.setPackageName(PACKAGE);
    editor.setClassName("android.widget.EditText");
    editor.setViewIdResourceName(PACKAGE + ":id/prompt");
    editor.setEditable(true);
    editor.setEnabled(true);
    editor.setVisibleToUser(true);
    editor.setBoundsInScreen(new Rect(10, 100, 990, 400));
    editor.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT);
    ShadowAccessibilityNodeInfo e = Shadow.extract(editor);
    e.setAccessibilityWindowInfo(window);
    e.setOnPerformActionListener(
        (action, args) -> {
          if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) {
            writes.incrementAndGet();
            received =
                args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)
                    .toString();
            return true;
          }
          return false;
        });
    Shadow.<ShadowAccessibilityNodeInfo>extract(root).addChild(editor);
    w.setRoot(root);
    Windows.source = window;
    broker = new CapabilityBroker(() -> 100L);
    connection = new ScreenConnectionEpoch<DshaAccessibilityService>();
    connection.connect(service);
    request =
        CapabilityRequest.create(
            "screen",
            "input",
            new RuntimeSnapshot.Epoch("fixture-install", 7, "fixture-runtime"),
            "fixture-install",
            "fixture-bridge",
            new ScreenTargetEvidence(0, WINDOW, PACKAGE),
            3,
            broker.epoch("screen"),
            1000);
    assertTrue(broker.authorize(request));
    context = new ScreenRequestContext(broker, request, () -> true, connection, true);
    nodes = new ScreenNodeLeaseStore<>(() -> 100L, ScreenSemanticNode::close);
    tree = nodes.begin(context.target(), context.serviceEpoch(), context.ownerIdentity());
    observed = new ScreenSemanticNode(editor);
    node = nodes.add(observed);
    executor = new ScreenActionExecutor(null, new ScreenObservationLedger(() -> 100L), nodes);
    assertNull(root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT));
  }

  @After
  public void cleanup() {
    nodes.clear();
    Windows.source = null;
    Focus.input = null;
  }

  private JSONObject explicit() throws Exception {
    return new JSONObject().put("text", "fixture prompt").put("treeId", tree).put("nodeId", node);
  }

  @Test
  public void legacyInputWithoutFocusRefusesWithoutWriting() throws Exception {
    assertEquals(
        "INPUT_NOT_FOCUSED",
        executor
            .execute(context, "input", new JSONObject().put("text", "fixture"))
            .getString("code"));
    assertEquals(0, writes.get());
    assertFalse(context.submitted());
  }

  @Test
  public void existingExplicitNodeWorksWithoutInputFocus() throws Exception {
    JSONObject result = executor.execute(context, "node", explicit().put("action", "set_text"));
    assertTrue(result.toString(), result.getBoolean("ok"));
    assertEquals(1, writes.get());
    assertEquals("fixture prompt", received);
  }

  @Test
  public void explicitInputUsesObservedNodeWithoutGuessingFocus() throws Exception {
    JSONObject result = executor.execute(context, "input", explicit());
    assertTrue(result.toString(), result.getBoolean("ok"));
    assertEquals(1, writes.get());
    assertEquals("fixture prompt", received);
  }

  @Test
  public void staleTreeIsNotReplacedByAnotherEditor() throws Exception {
    assertEquals(
        "STALE_NODE",
        executor
            .execute(context, "input", explicit().put("treeId", "stale-tree"))
            .getString("code"));
    assertEquals(0, writes.get());
    assertFalse(context.submitted());
  }

  @Test
  public void changedOwnerCannotConsumeObservedNode() throws Exception {
    tree = nodes.begin(context.target(), context.serviceEpoch(), "other-owner");
    node = nodes.add(new ScreenSemanticNode(editor));
    assertEquals("STALE_NODE", executor.execute(context, "input", explicit()).getString("code"));
    assertEquals(0, writes.get());
    assertFalse(context.submitted());
  }

  @Test
  public void changedSemanticIdentityRefusesBeforeDispatch() throws Exception {
    // 刷新后的句柄由平台提供；这里直接模拟该句柄语义已变，而非修改另一份复制快照。
    observed.node.setText("changed after observation");
    assertEquals("STALE_NODE", executor.execute(context, "input", explicit()).getString("code"));
    assertEquals(0, writes.get());
    assertFalse(context.submitted());
  }

  @Test
  public void missingTextActionIsNotInvented() throws Exception {
    editor.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT);
    tree = nodes.begin(context.target(), context.serviceEpoch(), context.ownerIdentity());
    node = nodes.add(new ScreenSemanticNode(editor));
    assertEquals(
        "NODE_ACTION_UNAVAILABLE",
        executor.execute(context, "input", explicit()).getString("code"));
    assertEquals(0, writes.get());
    assertFalse(context.submitted());
  }

  @Test
  public void incompleteNodeReferenceDoesNotFallBackToFocus() throws Exception {
    assertEquals(
        "INVALID_NODE_REFERENCE",
        executor
            .execute(context, "input", new JSONObject().put("text", "fixture").put("treeId", tree))
            .getString("code"));
    assertEquals(0, writes.get());
    assertFalse(context.submitted());
  }

  @Test
  public void explicitInputNeverSelectsPasswordNode() throws Exception {
    editor.setPassword(true);
    tree = nodes.begin(context.target(), context.serviceEpoch(), context.ownerIdentity());
    node = nodes.add(new ScreenSemanticNode(editor));
    assertEquals(
        "PASSWORD_INPUT_UNAVAILABLE",
        executor.execute(context, "input", explicit()).getString("code"));
    assertEquals(0, writes.get());
    assertFalse(context.submitted());
  }

  @Test
  public void textActionDoesNotMakeNonEditableNodeAnInputTarget() throws Exception {
    editor.setEditable(false);
    tree = nodes.begin(context.target(), context.serviceEpoch(), context.ownerIdentity());
    node = nodes.add(new ScreenSemanticNode(editor));
    assertEquals(
        "INPUT_NOT_EDITABLE", executor.execute(context, "input", explicit()).getString("code"));
    assertEquals(0, writes.get());
    assertFalse(context.submitted());
  }

  @Test
  public void legacyFocusedEditorStillAcceptsText() throws Exception {
    Focus.input = editor;
    JSONObject result =
        executor.execute(context, "input", new JSONObject().put("text", "focused fixture"));
    assertTrue(result.toString(), result.getBoolean("actionAccepted"));
    assertFalse(result.getBoolean("effectVerified"));
    assertEquals(1, writes.get());
    assertEquals("focused fixture", received);
  }

  @Test
  public void brokerRevocationPreventsDispatch() throws Exception {
    broker.cancel(request);
    assertThrows(
        DshaAccessibilityService.TargetChangedException.class,
        () -> executor.execute(context, "input", explicit()));
    assertEquals(0, writes.get());
    assertFalse(context.submitted());
  }

  @Test
  public void connectionRevocationPreventsDispatch() throws Exception {
    connection.revoke();
    assertThrows(
        DshaAccessibilityService.TargetChangedException.class,
        () -> executor.execute(context, "input", explicit()));
    assertEquals(0, writes.get());
    assertFalse(context.submitted());
  }

  @Test
  public void changedWindowPreventsDispatch() throws Exception {
    Shadow.<ShadowAccessibilityWindowInfo>extract(Windows.source).setId(WINDOW + 1);
    assertThrows(
        DshaAccessibilityService.TargetChangedException.class,
        () -> executor.execute(context, "input", explicit()));
    assertEquals(0, writes.get());
    assertFalse(context.submitted());
  }

  @Test
  public void incompleteTreeReferenceDoesNotFallBackToFocus() throws Exception {
    Focus.input = editor;
    assertEquals(
        "INVALID_NODE_REFERENCE",
        executor
            .execute(context, "input", new JSONObject().put("text", "fixture").put("nodeId", node))
            .getString("code"));
    assertEquals(0, writes.get());
    assertFalse(context.submitted());
  }

  @Test
  public void explicitNodeLeaseCannotBeReplayed() throws Exception {
    JSONObject first = executor.execute(context, "input", explicit());
    assertTrue(first.toString(), first.getBoolean("actionAccepted"));
    assertFalse(first.getBoolean("effectVerified"));
    assertEquals("STALE_NODE", executor.execute(context, "input", explicit()).getString("code"));
    assertEquals(1, writes.get());
  }
}
