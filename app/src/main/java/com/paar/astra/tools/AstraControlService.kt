package com.paar.astra.tools

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * "Astra control": the official, no-root way for Astra to press buttons and close apps on the
 * car's multimedia system (or phone). The system binds it only after the owner turns it on in
 * Settings > Accessibility; BIND_ACCESSIBILITY_SERVICE protects it and Astra never enables it
 * herself. It only acts when a validated tool asks (tap_text, close_app, go_home...); it never
 * reads or stores anything on its own.
 */
class AstraControlService : AccessibilityService() {

    /** The current screen: visible labels plus the node to click for each. */
    class Snapshot(val packageName: String?, val items: List<ScreenItem>, internal val targets: List<AccessibilityNodeInfo>)

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            event.packageName?.toString()?.let { lastWindowPackage = it }
        }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    /** Package of the app in front (the active window), falling back to the last window change. */
    fun foregroundPackage(): String? = rootInActiveWindow?.packageName?.toString() ?: lastWindowPackage

    fun global(action: Int): Boolean = performGlobalAction(action)

    /** Visible text and content descriptions of the active window, in screen order. */
    fun snapshot(): Snapshot {
        val root = rootInActiveWindow ?: return Snapshot(lastWindowPackage, emptyList(), emptyList())
        val items = ArrayList<ScreenItem>()
        val targets = ArrayList<AccessibilityNodeInfo>()
        walk(root, depth = 0) { node ->
            val label = (node.text?.toString()?.takeIf { it.isNotBlank() } ?: node.contentDescription?.toString())?.trim()
            if (!label.isNullOrEmpty()) {
                val target = clickableSelfOrAncestor(node)
                items += ScreenItem(label, clickable = target != null, editable = node.isEditable)
                targets += target ?: node
            }
        }
        return Snapshot(root.packageName?.toString(), items, targets)
    }

    /** Clicks the node behind [index]; falls back to a tap gesture at its center. */
    fun click(snapshot: Snapshot, index: Int): Boolean {
        val node = snapshot.targets.getOrNull(index) ?: return false
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        val r = Rect().also { node.getBoundsInScreen(it) }
        if (r.isEmpty) return false
        val path = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
        val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build()
        return dispatchGesture(gesture, null, null)
    }

    private fun walk(node: AccessibilityNodeInfo, depth: Int, visit: (AccessibilityNodeInfo) -> Unit) {
        if (depth > MAX_DEPTH || !node.isVisibleToUser) return
        visit(node)
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { walk(it, depth + 1, visit) }
        }
    }

    private fun clickableSelfOrAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var n: AccessibilityNodeInfo? = node
        var hops = 0
        while (n != null && hops <= MAX_CLICK_HOPS) {
            if (n.isClickable && n.isEnabled) return n
            n = n.parent
            hops++
        }
        return null
    }

    companion object {
        private const val MAX_DEPTH = 40
        private const val MAX_CLICK_HOPS = 6

        /** The connected service, or null while "Astra control" is off. */
        @Volatile var instance: AstraControlService? = null
            private set

        @Volatile private var lastWindowPackage: String? = null

        val running: Boolean get() = instance != null

        fun component(context: Context) = ComponentName(context, AstraControlService::class.java)

        /** Whether the owner turned on "Astra control" in Accessibility settings. */
        fun isEnabled(context: Context): Boolean {
            val flat = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val me = component(context)
            return flat.split(':').any { ComponentName.unflattenFromString(it) == me }
        }
    }
}
