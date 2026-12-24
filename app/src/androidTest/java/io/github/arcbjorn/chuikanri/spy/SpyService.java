package io.github.arcbjorn.chuikanri.spy;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * An accessibility service that does not claim to help with a disability, like many automation and password apps.
 * It is part of the test package only. Java, because the test package has no Kotlin library of its own.
 */
public class SpyService extends AccessibilityService {
    static volatile SpyService running;

    @Override protected void onServiceConnected() { running = this; }
    @Override public void onDestroy() { running = null; super.onDestroy(); }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    @Override public void onInterrupt() { }

    boolean sees(String word) { return sees(getRootInActiveWindow(), word); }

    private static boolean sees(AccessibilityNodeInfo node, String word) {
        if (node == null) return false;
        if (has(node.getText(), word) || has(node.getContentDescription(), word)) return true;
        for (int i = 0; i < node.getChildCount(); i++) if (sees(node.getChild(i), word)) return true;
        return false;
    }

    private static boolean has(CharSequence text, String word) { return text != null && text.toString().contains(word); }
}
