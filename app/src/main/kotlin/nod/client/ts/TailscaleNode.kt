package nod.client.ts

import android.content.Context
import nod.client.data.AppSettings

/** What the app asks of the phone's own Tailscale node. Tests put another one in its place. */
interface TailscaleNode {
    /** Starts the node, or says how the running one is. A node that serves another address stays as it is. */
    fun start(context: Context, settings: AppSettings, authKey: String? = null): TailscaleStart

    /** Stops the node and starts it for [settings], with nobody else's start in between. */
    fun restart(context: Context, settings: AppSettings, authKey: String? = null): TailscaleStart

    /** Looks again after the sign-in in the browser. */
    fun refresh(context: Context, settings: AppSettings): TailscaleStart

    /** Asks the node itself when nothing gets through any more: its sign-in may have run out. */
    fun recheck(context: Context, settings: AppSettings): TailscaleStart

    /**
     * Holds the running node to the computer Nod answered from (NET-8). Without this, only the next start would.
     * False when the node does not run or already holds to another one.
     */
    fun pin(peer: String): Boolean

    /** Takes this phone out of the tailnet and deletes the node's state. False when Tailscale did not hear of it. */
    fun signOut(context: Context): Boolean

    fun loginUrl(): String

    /** True when the last start's tunnels were refused because another computer answers under Nod's name (NET-8). */
    fun peerChanged(): Boolean
}
