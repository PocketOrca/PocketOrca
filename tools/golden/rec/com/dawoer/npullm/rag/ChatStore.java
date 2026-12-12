package com.dawoer.npullm.rag;

/** 录制用最小替身：只提供 MemoryWindows 依赖的 MAIN_CID，值由 probe-memwin.sh 从真实
 *  rag/ChatStore.java 里抽取后注入（不手写、不猜）。 */
public final class ChatStore {
    public static final String MAIN_CID = "__MAIN_CID__";
}
